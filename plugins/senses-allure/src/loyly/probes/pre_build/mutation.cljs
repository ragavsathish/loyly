(ns loyly.probes.pre-build.mutation
  "AST-driven mutation testing probe for loyly.probes.pre-build."
  (:require ["acorn" :as acorn]
            ["node:child_process" :as cp]
            ["node:fs" :as fs]
            ["node:path" :as path]
            [clojure.string :as str]
            [loyly.probes.common :as c]
            [promesa.core :as p]))

(def ^:private mut-skip-dirs #{"node_modules" "test" "tests" "data" "evidence" ".git"})
(def ^:private mut-bin-ops {"===" "!==" "!==" "===" ">=" "<" "<=" ">" ">" "<=" "<" ">=" "+" "-" "-" "+"})
(def ^:private mut-log-ops {"&&" "||" "||" "&&"})
(def ^:private test-file-re (js/RegExp. "\\.test\\.m?js$" "i"))

(defn- js-source-file? [nm]
  (and (or (str/ends-with? nm ".mjs") (str/ends-with? nm ".js"))
       (not (.test test-file-re nm))))

(defn- entry->js-files [discover-fn dir rel-base ent]
  (let [nm (.-name ent)
        full (.join path dir nm)
        rel (if (str/blank? rel-base) nm (.join path rel-base nm))]
    (cond
      (str/starts-with? nm ".") nil
      (.isDirectory ent) (when-not (contains? mut-skip-dirs nm) (discover-fn full rel))
      (js-source-file? nm) [rel]
      :else nil)))

(defn- discover-js-files [dir rel-base]
  (let [entries (sort-by #(.-name %) (array-seq (.readdirSync fs dir #js {:withFileTypes true})))]
    (vec (mapcat #(entry->js-files discover-js-files dir rel-base %) entries))))

(defn- ast-node? [x]
  (and (some? x) (string? (.-type x))))

(defn- operator-mutant [{:keys [node src file kind op-map]}]
  (let [op (.-operator node)
        rep (get op-map op)
        idx (when rep (.indexOf src op (.-end (.-left node))))]
    (when (and rep (not= -1 idx) (< idx (.-start (.-right node))))
      {:file file :line (.-line (.-start (.-loc node)))
       :kind kind :op (str op "->" rep)
       :start idx :end (+ idx (count op)) :rep rep})))

(defn- node->mutant [node src file]
  (let [t (.-type node)]
    (cond
      (= t "BinaryExpression") (operator-mutant {:node node :src src :file file :kind "BinaryExpression" :op-map mut-bin-ops})
      (= t "LogicalExpression") (operator-mutant {:node node :src src :file file :kind "LogicalExpression" :op-map mut-log-ops})
      (and (= t "Literal") (boolean? (.-value node)))
      (let [v (.-value node)]
        {:file file :line (.-line (.-start (.-loc node)))
         :kind "BooleanLiteral" :op (str v "->" (not v))
         :start (.-start node) :end (.-end node) :rep (str (not v))}))))

(defn- child-ast-nodes [node]
  (mapcat (fn [k]
            (let [v (aget node k)]
              (cond
                (#{"loc" "start" "end"} k) nil
                (js/Array.isArray v) (filter ast-node? (array-seq v))
                (ast-node? v) [v]
                :else nil)))
          (array-seq (js/Object.keys node))))

(defn- walk-ast! [node src file acc]
  (when (ast-node? node)
    (when-let [m (node->mutant node src file)]
      (swap! acc conj m))
    (doseq [child (child-ast-nodes node)]
      (walk-ast! child src file acc))))

(defn- parse-js-ast [src]
  (try
    (.parse acorn src #js {:ecmaVersion "latest" :sourceType "module" :locations true})
    (catch :default _
      (.parse acorn src #js {:ecmaVersion "latest" :sourceType "script" :locations true}))))

(defn- collect-file-mutants [root-dir f]
  (let [src (.readFileSync fs (.join path root-dir f) "utf8")
        acc (atom [])]
    (walk-ast! (parse-js-ast src) src f acc)
    @acc))

(defn- sample-mutants [per-file]
  (vec (mapcat (fn [fc]
                 (when (seq fc)
                   (let [step (max 1 (int (js/Math.floor (/ (count fc) 4))))]
                     (take 4 (take-nth step fc)))))
               per-file)))

(defn- run-test-sh [dir]
  (js/Promise.
   (fn [resolve]
     (let [proc (.spawn cp (.join path dir "test.sh") #js [] #js {:stdio "ignore"})
           done (atom false)
           finish! (fn [code] (when (compare-and-set! done false true) (resolve code)))
           timer (js/setTimeout (fn []
                                  (try (.kill proc "SIGKILL") (catch :default _ nil))
                                  (finish! 124))
                                20000)]
       (.once proc "exit" (fn [code]
                            (js/clearTimeout timer)
                            (finish! (if (nil? code) 1 code))))))))

(defn- run-worker! [{:keys [root-dir w picked next-idx report]}]
  (let [wdir (str "/tmp/mut-w" w)]
    (.cpSync fs root-dir wdir #js {:recursive true})
    (p/loop []
      (let [idx (dec (swap! next-idx inc))]
        (when (< idx (count picked))
          (let [m (nth picked idx)
                target (.join path wdir (:file m))
                bak (.readFileSync fs target "utf8")]
            (.writeFileSync fs target (str (subs bak 0 (:start m)) (:rep m) (subs bak (:end m))))
            (p/let [code (run-test-sh wdir)]
              (.writeFileSync fs target bak)
              (swap! report assoc idx
                     {"file" (:file m) "line" (:line m) "kind" (:kind m)
                      "op" (:op m) "killed" (not= 0 code) "exit_code" code})
              (p/recur))))))))

(defn- summarize-by-file [rep]
  (into {}
        (for [[f rs] (group-by #(get % "file") rep)
              :let [k (count (filter #(get % "killed") rs))
                    s (- (count rs) k)
                    rate (js/Number (.toFixed (* 100 (/ k (max 1 (count rs)))) 1))]]
          [f {"sampled" (count rs) "killed" k "survived" s "kill_rate_pct" rate}])))

(defn probe-mutation! []
  (let [root-dir "/tmp/run"
        src-dir (.join path root-dir "src")
        files (if (.existsSync fs src-dir)
                (discover-js-files src-dir "src")
                (discover-js-files root-dir ""))]
    (when (empty? files)
      (js/console.error "no candidate JS/MJS source files found under /tmp/run")
      (.exit js/process 2))
    (let [per-file (mapv #(collect-file-mutants root-dir %) files)
          total-cands (reduce + (map count per-file))
          picked (sample-mutants per-file)]
      (p/let [base-code (run-test-sh root-dir)]
        (when-not (zero? base-code)
          (js/console.error (str "baseline test.sh failed with exit " base-code " before mutation"))
          (.exit js/process 3))
        (let [workers (min 4 (max 1 (count picked)))
              next-idx (atom 0)
              report (atom (vec (repeat (count picked) nil)))]
          (p/let [_ (p/all (map #(run-worker! {:root-dir root-dir :w % :picked picked
                                               :next-idx next-idx :report report})
                                (range workers)))
                  rep @report
                  killed (count (filter #(get % "killed") rep))
                  by-file (summarize-by-file rep)]
            (c/emit-json! {"engine" "acorn-ast" "total_candidates" total-cands
                           "files_covered" (count by-file) "workers" workers
                           "sampled" (count picked) "killed" killed "survived" (- (count rep) killed)
                           "kill_rate_pct" (js/Number (.toFixed (* 100 (/ killed (max 1 (count picked)))) 1))
                           "by_file" by-file "report" rep})))))))
