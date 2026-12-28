#!/usr/bin/env bb
;; Static analysis for loyly-clj (.clj, .cljc, .cljs):
;;   lint          clj-kondo + splint (advisory idioms) + loyly product-literal / deep-import rules
;;   lint:splint   noahtheduke/splint Clojure idiom linter
;;   analyze:deps  clj-kondo AST require-graph cycles (madge equivalent)
;;   analyze:dead  clj-kondo AST unreachable namespaces & unreferred public defs (carve-style)
;;   analyze:dupes token-hash near-dupes among top-level defns (jscpd-ish)
;;   analyze:metrics LOC / form / branch counts
(ns loyly.scripts.analyze
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.edn :as edn]
            [clojure.string :as str]))

(def root (-> *file* fs/parent fs/parent))
(def src (fs/path root "src"))
(def formal-src (fs/path root "formal" "src"))

(def banned-literals
  [{:value "01-011" :hint "BLIND_ITEM_ID"}
   {:value "01-booking-core" :hint "BOOKING_SLICE"}
   {:value "booking-core.panel.json" :hint "DEFAULT_PANEL_PLAN"}
   {:value "work/blind-review-011.txt" :hint "BLIND_REFUSAL_FILE"}
   {:value "blind-review-011.txt" :hint "basename(BLIND_REFUSAL_FILE)"}
   {:value "not reached: blind human review required" :hint "PENDING_HUMAN"}
   {:value "not reached: blind subagent review required" :hint "PENDING_SUBAGENT"}])

(def allow-product-path
  #"project/loyly\.cljc?|project/loyly/|formal/|scripts/")

(def entry-namespaces
  "CLI / formal roots that keep a namespace alive (knip/carve entry equivalents)."
  #{"loyly.audit-evidence"
    "loyly.demo"
    "loyly.drivers"
    "loyly.gen-checklist"
    "loyly.score"
    "loyly.scoreboard"
    "loyly.stamp-item-ids"
    "loyly.node.cli"
    "loyly.node.sqlite"
    "loyly.formal.main"
    "loyly.spec-check"
    "loyly.affordances"
    "loyly.posterior"
    "loyly.panel.browser"
    "loyly.panel.protocol"
    "loyly.panel.telemetry"
    "loyly.panel.runtime"
    "loyly.probes.pre-build"
    "loyly.probes.oci"})

(defn- clj-files []
  (->> (concat (fs/glob src "**.{clj,cljc,cljs}")
               (when (fs/directory? formal-src)
                 (fs/glob formal-src "**.{clj,cljc,cljs}")))
       (map str)
       sort))

(defn- rel [path]
  (str (fs/relativize root path)))

(defn- find-kondo []
  (or (fs/which "clj-kondo")
      (when (fs/exists? (fs/path (fs/home) ".local/bin/clj-kondo"))
        (str (fs/path (fs/home) ".local/bin/clj-kondo")))))

(def ^:private kondo-analysis-cache (atom nil))

(defn- kondo-analysis
  "Run clj-kondo semantic AST analysis once and cache {:namespace-definitions :namespace-usages :var-definitions :var-usages}."
  []
  (or @kondo-analysis-cache
      (let [kondo (find-kondo)]
        (when-not kondo
          (binding [*out* *err*] (println "clj-kondo not found; install to PATH or ~/.local/bin"))
          (System/exit 2))
        (let [cfg (pr-str {:output {:format :edn
                                    :analysis {:namespace-definitions true
                                               :namespace-usages true
                                               :var-definitions true
                                               :var-usages true}}})
              cmd (cond-> [kondo "--lint" (str src)
                           "--config" (str (fs/path root ".clj-kondo/config.edn"))
                           "--config" cfg]
                    (fs/directory? formal-src) (into ["--lint" (str formal-src)]))
              {:keys [out]} @(p/process cmd {:out :string :err :string :dir (str root)})
              parsed (:analysis (edn/read-string out))]
          (reset! kondo-analysis-cache parsed)
          parsed))))

(defn lint-kondo!
  "clj-kondo lint (eslint equivalent) across .clj, .cljc, and .cljs. Warnings fail the gate."
  []
  (let [kondo (find-kondo)]
    (when-not kondo
      (binding [*out* *err*]
        (println "clj-kondo not found; install to PATH or ~/.local/bin"))
      (System/exit 2))
    (let [{:keys [exit out err]}
          @(p/process (cond-> [kondo "--lint" (str src)
                               "--config" (str (fs/path root ".clj-kondo/config.edn"))]
                        (fs/directory? formal-src)
                        (into ["--lint" (str formal-src)]))
                      {:out :string :err :string :dir (str root)})]
      (print out)
      (print err)
      (when (pos? exit)
        (binding [*out* *err*]
          (println "clj-kondo reported findings (exit" exit ")"))
        (System/exit 1))
      :ok)))

(defn lint-splint!
  "Clojure idiom linting via noahtheduke/splint (advisory summary in analyze, detailed in lint:splint)."
  [& {:keys [verbose?]}]
  (try
    (require '[noahtheduke.splint] '[noahtheduke.splint.runner :as sr])
    (let [run-fn (resolve 'noahtheduke.splint.runner/run)
          paths (cond-> [(str src)]
                  (fs/directory? formal-src) (conj (str formal-src)))
          args (into (if verbose? ["--output" "simple"] ["--silent"]) paths)
          res (run-fn args)
          diags (:diagnostics res)
          by-rule (sort-by (comp - count val) (group-by :rule-name diags))]
      (when (and verbose? (seq diags))
        (doseq [[rule xs] (take 15 by-rule)]
          (println (format "  splint %3d  %s" (count xs) rule))))
      (println (str "lint:splint OK (" (count diags) " advisory idiom hints across " (count by-rule) " rules)"))
      :ok)
    (catch Exception e
      (binding [*out* *err*]
        (println "lint:splint skipped (splint not on classpath):" (ex-message e)))
      :skipped)))

(defn- product-literal-hits [path text]
  (when-not (re-find allow-product-path (str/replace path "\\" "/"))
    (for [lit banned-literals
          :when (str/includes? text (:value lit))]
      lit)))

(defn lint-product-literals!
  "Port of eslint-plugin-loyly/no-product-literals."
  []
  (let [hits
        (vec
         (mapcat
          (fn [path]
            (let [text (slurp path)]
              (for [lit (product-literal-hits path text)]
                {:path (rel path) :literal (:value lit) :hint (:hint lit)})))
          (clj-files)))]
    (doseq [h hits]
      (binding [*out* *err*]
        (println (str (:path h) ": hard-coded product literal "
                      (pr-str (:literal h))
                      " — import " (:hint h)
                      " from loyly.project.loyly instead."))))
    (when (seq hits)
      (System/exit 1))
    :ok))

(defn lint-deep-project-imports!
  "Port of eslint-plugin-loyly/no-deep-project-imports."
  []
  (let [re #"\[loyly\.project\.loyly\.(identity|blind-policy|blind-answer|blind-probe|schemas)\b"
        hits
        (vec
         (keep
          (fn [path]
            (when-not (re-find #"project/loyly\.cljc?|project/loyly/"
                               (str/replace path "\\" "/"))
              (when (re-find re (slurp path))
                {:path (rel path)})))
          (clj-files)))]
    (doseq [h hits]
      (binding [*out* *err*]
        (println (str (:path h)
                      ": import from loyly.project.loyly instead of deep project.loyly.* paths."))))
    (when (seq hits)
      (System/exit 1))
    :ok))

(defn- ast-require-graph
  "Build {ns-name #{required-loyly-ns ...}} directly from clj-kondo AST analysis."
  []
  (let [{:keys [namespace-definitions namespace-usages]} (kondo-analysis)
        defined (into {} (map (fn [{:keys [name filename]}] [(str name) filename]) namespace-definitions))
        base (into {} (map (fn [n] [n #{}]) (keys defined)))]
    {:ns->path defined
     :graph (reduce (fn [g {:keys [from to]}]
                      (let [f (str from) t (str to)]
                        (if (and (contains? defined f) (contains? defined t) (not= f t))
                          (update g f conj t)
                          g)))
                    base
                    namespace-usages)}))

(defn analyze-deps!
  "Semantic clj-kondo AST require-graph — fail on cycles (madge equivalent)."
  []
  (let [{:keys [graph]} (ast-require-graph)
        cycles (atom [])]
    (letfn [(visit [node path seen]
              (cond
                (some #{node} path)
                (swap! cycles conj (conj (vec (drop-while #(not= % node) path)) node))
                (contains? seen node) nil
                :else
                (doseq [nxt (get graph node)]
                  (when (contains? graph nxt)
                    (visit nxt (conj path node) (conj seen node))))))]
      (doseq [n (keys graph)]
        (visit n [] #{})))
    (let [uniq (distinct @cycles)]
      (doseq [c uniq]
        (binding [*out* *err*]
          (println "circular require:" (str/join " -> " c))))
      (when (seq uniq)
        (System/exit 1))
      (println (str "analyze:deps OK (" (count graph) " namespaces, no cycles, clj-kondo AST)"))
      :ok)))

(def ^:private barrel-namespaces
  "Intentional public re-export barrel namespaces."
  #{})

(defn analyze-dead!
  "Semantic clj-kondo AST reachability + unused public var detection (carve-style)."
  []
  (let [{:keys [ns->path graph]} (ast-require-graph)
        {:keys [var-definitions var-usages]} (kondo-analysis)
        reachable
        (loop [front (set (filter #(contains? graph %) entry-namespaces))
               seen #{}]
          (if (empty? front)
            seen
            (let [n (first front)
                  nxt (get graph n #{})]
              (recur (into (disj front n) (remove seen nxt))
                     (conj seen n)))))
        orphans (sort (remove reachable (keys graph)))
        used-vars (set (for [{:keys [to name]} var-usages]
                         [(str to) (str name)]))
        unused-defs
        (->> var-definitions
             (filter (fn [{:keys [ns private name]}]
                       (let [ns-s (str ns) nm (str name)]
                         (and (reachable ns-s)
                              (not private)
                              (not (contains? entry-namespaces ns-s))
                              (not (contains? barrel-namespaces ns-s))
                              (not= "-main" nm)
                              (not (contains? used-vars [ns-s nm]))))))
             (map (fn [{:keys [ns name filename]}]
                    {:ns (str ns) :def (str name) :path (rel filename)}))
             distinct
             (sort-by (juxt :ns :def))
             vec)]
    (doseq [n orphans]
      (binding [*out* *err*]
        (println (str "analyze:dead unused namespace: " n
                      " (" (rel (ns->path n)) ")"))))
    (doseq [u (take 50 unused-defs)]
      (binding [*out* *err*]
        (println (str "analyze:dead unused public var: " (:ns u) "/" (:def u)
                      " (" (:path u) ")"))))
    (when (or (seq orphans) (seq unused-defs))
      (binding [*out* *err*]
        (println (str "analyze:dead: " (count orphans) " unused ns, "
                      (count unused-defs) " unused public vars")))
      (System/exit 1))
    (println (str "analyze:dead OK (reachable " (count reachable)
                  "/" (count graph) " namespaces, clj-kondo AST)"))
    :ok))

(defn analyze-dupes!
  "Flag identical top-level defn bodies ≥ 6 lines (jscpd-ish)."
  []
  (let [forms
        (mapcat
         (fn [path]
           (let [raw (slurp path)
                 text (subs raw 0 (min (count raw) 20000))
                 heads (re-seq #"(?m)^\((defn-?)\s+([a-zA-Z*+!?_-][^\s)]*)" text)]
             (for [[_kind name] heads
                   :let [anchor (str "(defn" (when (= _kind "defn-") "-") " " name)
                         idx (.indexOf text anchor)
                         body (when (pos? idx) (subs text idx (min (+ idx 1200) (count text))))
                         lines (when body (count (str/split-lines body)))]
                   :when (and body (>= lines 6) (<= lines 350))]
               {:path (rel path) :name name :lines lines
                :hash (hash (str/replace body #"\s+" " "))})))
         (clj-files))
        by-hash (group-by :hash forms)
        dupes (filter #(> (count (val %)) 1) by-hash)]
    (doseq [[_ group] dupes]
      (binding [*out* *err*]
        (println (str "analyze:dupes near-identical defn (" (:lines (first group))
                      " lines): "
                      (str/join ", " (map #(str (:path %) "#" (:name %)) group))))))
    (when (seq dupes)
      (binding [*out* *err*]
        (println (str "analyze:dupes: " (count dupes) " duplicate groups (advisory)"))))
    (println (str "analyze:dupes OK (scanned; "
                  (count dupes) " advisory groups)"))
    :ok))

(defn analyze-metrics!
  "Lightweight Q-factor-ish metrics for .clj/.cljc/.cljs sources."
  []
  (let [files (clj-files)
        loc (reduce + (map #(count (str/split-lines (slurp %))) files))
        defs (reduce + (map #(count (re-seq #"(?m)^\(def(?:n|-|n-|protocol|macro)?" (slurp %))) files))
        high-branch
        (count
         (filter
          (fn [path]
            (let [t (slurp path)
                  branches (count (re-seq #"\(or\b|\(and\b|\(when\b|\(if\b|\(cond\b|\(case\b" t))]
              (> branches 40)))
          files))]
    (println (format "analyze:metrics files=%d loc=%d public-ish-forms=%d high-branch-files=%d"
                     (count files) loc defs high-branch))
    :ok))

(defn run-lint! []
  (lint-kondo!)
  (lint-splint!)
  (lint-product-literals!)
  (lint-deep-project-imports!)
  (println "lint OK"))

(defn run-analyze! []
  (lint-kondo!)
  (lint-splint!)
  (lint-product-literals!)
  (lint-deep-project-imports!)
  (analyze-deps!)
  (analyze-dead!)
  (analyze-dupes!)
  (analyze-metrics!)
  (println "analyze OK"))

(defn -main [& args]
  (let [task (or (first args) "all")]
    (case task
      "lint" (run-lint!)
      "lint:kondo" (do (lint-kondo!) (println "lint:kondo OK"))
      "lint:splint" (lint-splint! :verbose? true)
      "lint:loyly" (do (lint-product-literals!) (lint-deep-project-imports!)
                       (println "lint:loyly OK"))
      "analyze:deps" (analyze-deps!)
      "analyze:dead" (analyze-dead!)
      "analyze:dupes" (analyze-dupes!)
      "analyze:metrics" (analyze-metrics!)
      ("analyze" "all") (run-analyze!)
      (do (binding [*out* *err*]
            (println "usage: analyze.clj [lint|lint:kondo|lint:splint|lint:loyly|analyze|analyze:deps|analyze:dead|analyze:dupes|analyze:metrics]"))
          (System/exit 2)))))

(when (= *file* (System/getProperty "babashka.file"))
  (apply -main *command-line-args*))
