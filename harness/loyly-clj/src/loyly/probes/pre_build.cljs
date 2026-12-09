(ns loyly.probes.pre-build
  "ClojureScript container probes for pre-production measurements (.cljs under nbb).
   Replaces all inline JS strings in loyly.measure-allure and loyly.measure-extended."
  (:require ["acorn" :as acorn]
            ["autocannon$default" :as autocannon]
            ["fast-check" :as fc]
            ["node:child_process" :as cp]
            ["node:fs" :as fs]
            ["node:net" :as net]
            ["node:path" :as path]
            ["node:timers/promises" :as timers]
            [clojure.string :as str]
            [loyly.probes.common :as c]
            [promesa.core :as p]))

(def ^:private start-sh "/tmp/run/start.sh")

(defn- probe-net! []
  (js/Promise.
   (fn [resolve]
     (let [done (atom false)
           fin (fn [m]
                 (when (compare-and-set! done false true)
                   (c/emit-json! m)
                   (resolve nil)))
           s (.createConnection net #js {:host "1.1.1.1" :port 443 :timeout 2000})]
       (.on s "connect" (fn [] (.destroy s) (fin {"blocked" false "code" "CONNECTED"})))
       (.on s "error" (fn [e] (fin {"blocked" true "code" (or (.-code e) "ERROR") "message" (.-message e)})))
       (.on s "timeout" (fn [] (.destroy s) (fin {"blocked" true "code" "ETIMEDOUT" "message" "timeout"})))))))

(defn- probe-ro! [target-dir]
  (let [dir (or target-dir (if (.existsSync fs "/candidate") "/candidate" "/app"))]
    (try
      (.writeFileSync fs (str dir "/.loyly-ro-probe") "x")
      (c/emit-json! {"blocked" false "code" "WRITTEN" "path" dir})
      (catch :default e
        (c/emit-json! {"blocked" true "code" (or (.-code e) "ERROR") "message" (.-message e) "path" dir}))))
  (p/resolved nil))

(defn- probe-proc! []
  (let [txt (.readFileSync fs "/proc/self/status" "utf8")
        uid (if (fn? (.-getuid js/process)) (.getuid js/process) -1)
        gid (if (fn? (.-getgid js/process)) (.getgid js/process) -1)]
    (c/emit-json! {"uid" uid "gid" gid
                   "capEff" (c/proc-field txt "CapEff")
                   "capPrm" (c/proc-field txt "CapPrm")
                   "noNewPrivs" (c/proc-field txt "NoNewPrivs")
                   "nodeVersion" (.-version js/process)}))
  (p/resolved nil))

(defn- probe-latency! []
  (let [url "http://127.0.0.1:8911/"
        proc (c/start-app start-sh 8911 "/tmp/lat.json")]
    (c/with-finally
     (p/let [_ (c/wait-ready url 8000)
             res (p/loop [i 0 samples [] ok 0 errs 0]
                   (if (>= i 50)
                     {:samples (vec (sort samples)) :ok ok :errs errs}
                     (let [t0 (.now js/performance)]
                       (p/let [outcome (p/catch
                                        (p/let [r (js/fetch url)
                                                _ (.text r)
                                                dt (- (.now js/performance) t0)
                                                st (.-status r)]
                                          {:dt dt :ok? (and (>= st 200) (< st 500))})
                                        (fn [_] {:dt nil :ok? false}))]
                         (p/recur (inc i)
                                  (if (:dt outcome) (conj samples (:dt outcome)) samples)
                                  (if (:ok? outcome) (inc ok) ok)
                                  (if (:ok? outcome) errs (inc errs)))))))
             s (:samples res)
             pct (fn [q]
                   (if (seq s)
                     (let [idx (min (dec (count s)) (int (js/Math.floor (* (dec (count s)) q))))]
                       (js/Number (.toFixed (nth s idx) 2)))
                     0))]
       (c/emit-json! {"requests" 50 "ok" (:ok res) "errors" (:errs res)
                      "min_ms" (pct 0) "p50_ms" (pct 0.5) "p95_ms" (pct 0.95)
                      "p99_ms" (pct 0.99) "max_ms" (pct 1)}))
     (fn [] (c/stop-app! proc)))))

(defn- select-combos [selects]
  (if (empty? selects)
    [{}]
    (let [[h & t] selects
          limit (if (empty? t) 7 4)
          rest-combos (select-combos t)]
      (vec (take 32 (for [v (take limit (:opts h))
                          r rest-combos]
                      (assoc r (:name h) v)))))))

(defn- probe-restore! []
  (let [base "http://127.0.0.1:8912"
        df "/tmp/restore-probe.json"
        marker "restore-42"
        proc-atom (atom (c/start-app start-sh 8912 df))]
    (c/with-finally
     (p/let [html (c/wait-ready (str base "/") 8000)
             f (c/parse-form html)
             _ (when-not f (throw (js/Error. "no HTML form discovered on /")))
             target (c/marker-input-name (:inputs f))
             saved (p/loop [combos (select-combos (:selects f))]
                     (if-let [combo (first combos)]
                       (let [params (js/URLSearchParams.)]
                         (doseq [{:keys [name type value]} (:inputs f)]
                           (.set params name (cond
                                               (= name target) marker
                                               (not (str/blank? value)) value
                                               (= type "time") "17:00"
                                               :else marker)))
                         (doseq [[k v] combo] (.set params k v))
                         (p/let [r (js/fetch (str base (:action f))
                                             #js {:method "POST"
                                                  :headers #js {"content-type" "application/x-www-form-urlencoded"}
                                                  :body (.toString params)})
                                 _ (.text r)
                                 body (p/then (js/fetch (str base "/")) #(.text %))]
                           (if (and (str/includes? body marker) (.existsSync fs df))
                             {:saved true :chosen combo :post-status (.-status r)}
                             (p/recur (rest combos)))))
                       {:saved false}))
             _ (when-not (:saved saved)
                 (throw (js/Error. (str "no form submission persisted marker " marker))))
             sha-before (c/sha256-hex (.readFileSync fs df))
             _ (c/stop-app! @proc-atom)
             _ (reset! proc-atom (c/start-app start-sh 8912 df))
             h-after (c/wait-ready (str base "/") 8000)
             sha-after (c/sha256-hex (.readFileSync fs df))]
       (c/emit-json! {"action" (:action f) "chosen" (:chosen saved)
                      "post_status" (:post-status saved) "marker" marker
                      "persisted_before" true
                      "restored_after_restart" (and (str/includes? h-after marker) (= sha-before sha-after))
                      "data_sha256_match" (= sha-before sha-after)
                      "data_sha256" sha-after}))
     (fn [] (c/stop-app! @proc-atom)))))

(defn- probe-fuzz! []
  (let [base "http://127.0.0.1:8913"
        proc (c/start-app start-sh 8913 "/tmp/fuzz.json")]
    (c/with-finally
     (p/let [h0 (c/wait-ready (str base "/") 8000)
             f (c/parse-form h0)
             act (or (:action f) "/bookings")
             xss "<script>alert(1)</script>"
             cases [["POST" act {"content-type" "application/json"} "{not-json"]
                    ["POST" act {"content-type" "application/json"} "{\"a\":"]
                    ["POST" act {"content-type" "application/json"} "null"]
                    ["POST" act {"content-type" "application/json"} "[]"]
                    ["POST" act {"content-type" "application/json"} "\"\""]
                    ["POST" act {"content-type" "application/x-www-form-urlencoded"} ""]
                    ["POST" act {"content-type" "application/x-www-form-urlencoded"} (str "household=" (apply str (repeat 32768 "A")))]
                    ["POST" act {"content-type" "application/x-www-form-urlencoded"} (str "household=" (js/encodeURIComponent xss))]
                    ["POST" act {"content-type" "application/x-www-form-urlencoded"} (str "household=" (js/encodeURIComponent "' OR 1=1 --"))]
                    ["POST" act {"content-type" "application/x-www-form-urlencoded"} "household=%00%01%02&weekday=Noday&start=99:99"]
                    ["POST" act {"content-type" "application/x-www-form-urlencoded"} "household=%E2%80%AEtest&resource=..%2F..%2Fetc"]
                    ["POST" act {"content-type" "text/plain"} "raw-plain-body"]
                    ["GET" "/../../../etc/passwd" {} nil]
                    ["GET" "/%FF%FE%00" {} nil]
                    ["GET" (str act "/nonexistent-id-9999") {} nil]
                    ["DELETE" (str act "/../../etc/passwd") {} nil]
                    ["PUT" act {"content-type" "application/json"} "{}"]
                    ["PATCH" act {"content-type" "application/json"} "{}"]
                    ["POST" "/nonexistent-endpoint" {"content-type" "application/json"} "{}"]
                    ["GET" (str "/?q=" (js/encodeURIComponent xss)) {} nil]]
             res (p/loop [rem-cases cases statuses [] five-xx 0]
                   (if-let [[m pt hdrs b] (first rem-cases)]
                     (let [opts (cond-> {:method m :headers hdrs} (some? b) (assoc :body b))]
                       (p/let [r (js/fetch (str base pt) (clj->js opts))
                               _ (.text r)
                               st (.-status r)]
                         (p/recur (rest rem-cases)
                                  (conj statuses {"method" m "path" (subs pt 0 (min 40 (count pt))) "status" st})
                                  (if (>= st 500) (inc five-xx) five-xx))))
                     {:statuses statuses :five-xx five-xx}))
             fin (js/fetch (str base "/"))
             fin-body (.text fin)]
       (c/emit-json! {"cases_sent" (count cases) "five_xx_count" (:five-xx res)
                      "server_alive" (nil? (.-exitCode proc))
                      "final_get_status" (.-status fin)
                      "xss_reflected" (str/includes? fin-body xss)
                      "statuses" (:statuses res)}))
     (fn [] (c/stop-app! proc)))))

(defn- probe-property! []
  (let [base "http://127.0.0.1:8921"
        df "/tmp/prop.json"
        proc (c/start-app start-sh 8921 df)
        counters (atom {:ops 0 :five-xx 0 :json-ok 0 :get-ok 0})]
    (c/with-finally
     (p/let [html (c/wait-ready (str base "/") 8000)
             f (c/parse-form html)
             _ (when-not f (throw (js/Error. "no form")))
             cmd-arb (.record fc #js {:marker (.stringMatching fc #"^[a-z0-9-]{2,12}$")
                                      :seed (.nat fc #js {:max 1000})})
             prop (.asyncProperty fc (.array fc cmd-arb #js {:minLength 3 :maxLength 6})
                                  (fn [seq-js]
                                    (p/loop [xs (array-seq seq-js)]
                                      (if-let [item (first xs)]
                                        (p/let [r (js/fetch (str base (:action f))
                                                            #js {:method "POST"
                                                                 :headers #js {"content-type" "application/x-www-form-urlencoded"}
                                                                 :body (c/build-body f (str "prop-" (.-marker item)) (.-seed item))})
                                                _ (.text r)
                                                g (js/fetch (str base "/"))
                                                _ (.text g)]
                                          (swap! counters update :ops inc)
                                          (when (>= (.-status r) 500) (swap! counters update :five-xx inc))
                                          (when (= 200 (.-status g)) (swap! counters update :get-ok inc))
                                          (if (.existsSync fs df)
                                            (do (js/JSON.parse (.readFileSync fs df "utf8"))
                                                (swap! counters update :json-ok inc))
                                            (swap! counters update :json-ok inc))
                                          (if (or (>= (.-status r) 500) (not= 200 (.-status g)))
                                            false
                                            (p/recur (rest xs))))
                                        true))))
             _ (.assert fc prop #js {:seed 42 :numRuns 8})
             {:keys [ops five-xx json-ok get-ok]} @counters]
       (c/emit-json! {"engine" "fast-check" "seed" 42 "operations" ops
                      "five_xx" five-xx "get_ok" get-ok "json_valid_steps" json-ok
                      "alive" (nil? (.-exitCode proc))}))
     (fn [] (c/stop-app! proc)))))

(def ^:private mut-skip-dirs #{"node_modules" "test" "tests" "data" "evidence" ".git"})
(def ^:private mut-bin-ops {"===" "!==" "!==" "===" ">=" "<" "<=" ">" ">" "<=" "<" ">=" "+" "-" "-" "+"})
(def ^:private mut-log-ops {"&&" "||" "||" "&&"})

(def ^:private test-file-re (js/RegExp. "\\.test\\.m?js$" "i"))

(defn- discover-js-files [dir rel-base]
  (let [entries (sort-by #(.-name %) (array-seq (.readdirSync fs dir #js {:withFileTypes true})))]
    (vec (mapcat (fn [ent]
                   (let [nm (.-name ent)]
                     (when-not (str/starts-with? nm ".")
                       (let [full (.join path dir nm)
                             rel (if (str/blank? rel-base) nm (.join path rel-base nm))]
                         (cond
                           (.isDirectory ent) (when-not (contains? mut-skip-dirs nm) (discover-js-files full rel))
                           (and (or (str/ends-with? nm ".mjs") (str/ends-with? nm ".js"))
                                (not (.test test-file-re nm)))
                           [rel]
                           :else nil)))))
                 entries))))

(defn- ast-node? [x]
  (and (some? x) (string? (.-type x))))

(defn- walk-ast! [node src file acc]
  (when (ast-node? node)
    (let [t (.-type node)]
      (cond
        (and (= t "BinaryExpression") (contains? mut-bin-ops (.-operator node)))
        (let [op (.-operator node)
              rep (get mut-bin-ops op)
              idx (.indexOf src op (.-end (.-left node)))]
          (when (and (not= -1 idx) (< idx (.-start (.-right node))))
            (swap! acc conj {:file file :line (.-line (.-start (.-loc node)))
                             :kind "BinaryExpression" :op (str op "->" rep)
                             :start idx :end (+ idx (count op)) :rep rep})))

        (and (= t "LogicalExpression") (contains? mut-log-ops (.-operator node)))
        (let [op (.-operator node)
              rep (get mut-log-ops op)
              idx (.indexOf src op (.-end (.-left node)))]
          (when (and (not= -1 idx) (< idx (.-start (.-right node))))
            (swap! acc conj {:file file :line (.-line (.-start (.-loc node)))
                             :kind "LogicalExpression" :op (str op "->" rep)
                             :start idx :end (+ idx (count op)) :rep rep})))

        (and (= t "Literal") (boolean? (.-value node)))
        (let [v (.-value node)]
          (swap! acc conj {:file file :line (.-line (.-start (.-loc node)))
                           :kind "BooleanLiteral" :op (str v "->" (not v))
                           :start (.-start node) :end (.-end node) :rep (str (not v))}))))
    (doseq [k (array-seq (js/Object.keys node))]
      (when-not (#{"loc" "start" "end"} k)
        (let [v (aget node k)]
          (cond
            (js/Array.isArray v) (doseq [x (array-seq v)] (walk-ast! x src file acc))
            (ast-node? v) (walk-ast! v src file acc)))))))

(defn- run-test-sh [dir]
  (js/Promise.
   (fn [resolve]
     (let [proc (.spawn cp (.join path dir "test.sh") #js [] #js {:stdio "ignore"})
           done (atom false)
           timer (js/setTimeout (fn []
                                  (when (compare-and-set! done false true)
                                    (try (.kill proc "SIGKILL") (catch :default _ nil))
                                    (resolve 124)))
                                20000)]
       (.once proc "exit" (fn [code]
                            (when (compare-and-set! done false true)
                              (js/clearTimeout timer)
                              (resolve (if (nil? code) 1 code)))))))))

(defn- probe-mutation! []
  (let [root-dir "/tmp/run"
        src-dir (.join path root-dir "src")
        files (if (.existsSync fs src-dir)
                (discover-js-files src-dir "src")
                (discover-js-files root-dir ""))]
    (when (empty? files)
      (js/console.error "no candidate JS/MJS source files found under /tmp/run")
      (.exit js/process 2))
    (let [per-file (mapv (fn [f]
                           (let [src (.readFileSync fs (.join path root-dir f) "utf8")
                                 ast (try (.parse acorn src #js {:ecmaVersion "latest" :sourceType "module" :locations true})
                                          (catch :default _
                                            (.parse acorn src #js {:ecmaVersion "latest" :sourceType "script" :locations true})))
                                 acc (atom [])]
                             (walk-ast! ast src f acc)
                             @acc))
                         files)
          total-cands (reduce + (map count per-file))
          picked (vec (mapcat (fn [fc]
                                (when (seq fc)
                                  (let [step (max 1 (int (js/Math.floor (/ (count fc) 4))))]
                                    (take 4 (take-nth step fc)))))
                              per-file))]
      (p/let [base-code (run-test-sh root-dir)]
        (when-not (zero? base-code)
          (js/console.error (str "baseline test.sh failed with exit " base-code " before mutation"))
          (.exit js/process 3))
        (let [workers (min 4 (max 1 (count picked)))
              next-idx (atom 0)
              report (atom (vec (repeat (count picked) nil)))]
          (p/let [_ (p/all (map (fn [w]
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
                                (range workers)))
                  rep @report
                  killed (count (filter #(get % "killed") rep))
                  survived (- (count rep) killed)
                  by-file (into {}
                                (for [[f rs] (group-by #(get % "file") rep)
                                      :let [k (count (filter #(get % "killed") rs))
                                            s (- (count rs) k)
                                            rate (js/Number (.toFixed (* 100 (/ k (max 1 (count rs)))) 1))]]
                                  [f {"sampled" (count rs) "killed" k "survived" s "kill_rate_pct" rate}]))]
            (c/emit-json! {"engine" "acorn-ast" "total_candidates" total-cands
                           "files_covered" (count by-file) "workers" workers
                           "sampled" (count picked) "killed" killed "survived" survived
                           "kill_rate_pct" (js/Number (.toFixed (* 100 (/ killed (max 1 (count picked)))) 1))
                           "by_file" by-file "report" rep})))))))

(defn- run-autocannon [opts]
  (js/Promise.
   (fn [resolve reject]
     (autocannon opts (fn [err res]
                        (if err (reject err) (resolve res)))))))

(defn- probe-benchmark! []
  (let [base "http://127.0.0.1:8922"
        proc (c/start-app start-sh 8922 "/tmp/bench.json")]
    (c/with-finally
     (p/let [_ (c/wait-ready (str base "/") 8000)
             r (run-autocannon #js {:url base :connections 10 :amount 300
                                    :requests #js [#js {:method "GET" :path "/"}]})
             ok (or (aget r "2xx") 0)
             err (+ (or (.-errors r) 0) (or (.-timeouts r) 0) (or (.-non2xx r) 0))]
       (c/emit-json! {"engine" "autocannon" "requests" (.-total (.-requests r))
                      "concurrency" 10 "ok" ok "errors" err
                      "elapsed_ms" (js/Number (.toFixed (* (.-duration r) 1000) 1))
                      "req_per_sec" (js/Number (.toFixed (.-average (.-requests r)) 1))
                      "mean_ms" (js/Number (.toFixed (.-average (.-latency r)) 2))
                      "p50_ms" (.-p50 (.-latency r))
                      "p95_ms" (.-p97_5 (.-latency r))
                      "p99_ms" (.-p99 (.-latency r))}))
     (fn [] (c/stop-app! proc)))))

(defn- probe-load! []
  (let [base "http://127.0.0.1:8923"
        proc (c/start-app start-sh 8923 "/tmp/load.json")]
    (c/with-finally
     (p/let [html (c/wait-ready (str base "/") 8000)
             f (c/parse-form html)
             act (or (:action f) "/bookings")
             reqs (cond-> [{:method "GET" :path "/"} {:method "GET" :path "/"}]
                    f (conj {:method "POST" :path act
                             :headers {"content-type" "application/x-www-form-urlencoded"}
                             :body (c/build-body f "load-1" 1)}))
             r (run-autocannon #js {:url base :connections 20 :amount 160 :requests (clj->js reqs)})
             total (or (.-total (.-requests r)) 1)
             five-xx (or (aget r "5xx") 0)
             net-err (+ (or (.-errors r) 0) (or (.-timeouts r) 0))
             ok (max 0 (- total five-xx net-err))]
       (c/emit-json! {"engine" "autocannon" "concurrency" 20 "total_requests" total
                      "ok" ok "five_xx" five-xx "net_errors" net-err
                      "error_rate_pct" (js/Number (.toFixed (* 100 (/ (+ five-xx net-err) total)) 2))
                      "req_per_sec" (js/Number (.toFixed (.-average (.-requests r)) 1))
                      "p95_ms" (.-p97_5 (.-latency r)) "p99_ms" (.-p99 (.-latency r))}))
     (fn [] (c/stop-app! proc)))))

(defn- probe-perf! []
  (let [url "http://127.0.0.1:8924/"
        t0 (.now js/performance)
        proc (c/start-app start-sh 8924 "/tmp/perf.json")]
    (c/with-finally
     (p/let [h (c/wait-ready url 8000)
             cold-ms (js/Number (.toFixed (- (.now js/performance) t0) 1))
             idle-rss (c/rss-kb (.-pid proc))
             _ (p/loop [i 0]
                 (when (< i 50)
                   (p/let [r (js/fetch url) _ (.text r)]
                     (p/recur (inc i)))))]
       (c/emit-json! {"cold_start_ms" cold-ms "idle_rss_kb" idle-rss
                      "post_load_rss_kb" (c/rss-kb (.-pid proc))
                      "payload_bytes" (.byteLength js/Buffer h "utf8")}))
     (fn [] (c/stop-app! proc)))))

(defn- probe-profile! []
  (.mkdirSync fs "/tmp/prof" #js {:recursive true})
  (let [url "http://127.0.0.1:8925/"
        proc (c/start-app start-sh 8925 "/tmp/prof.json"
                          {:extra-env {"NODE_OPTIONS" "--cpu-prof --cpu-prof-dir=/tmp/prof"}})]
    (p/let [_ (c/with-finally
               (p/let [_ (c/wait-ready url 8000)
                       _ (p/loop [i 0]
                           (when (< i 100)
                             (p/let [r (js/fetch url) _ (.text r)]
                               (p/recur (inc i)))))]
                 nil)
               (fn [] (c/stop-app! proc)))
            files (->> (array-seq (.readdirSync fs "/tmp/prof"))
                       (filter #(str/ends-with? % ".cpuprofile"))
                       sort
                       vec)]
      (when (empty? files) (throw (js/Error. "no .cpuprofile emitted")))
      (let [prof (js->clj (js/JSON.parse (.readFileSync fs (str "/tmp/prof/" (first files)) "utf8")))
            nodes (or (get prof "nodes") [])
            samples (or (get prof "samples") [])
            id->fn (into {} (map (fn [n]
                                   [(get n "id")
                                    (let [fn-name (get-in n ["callFrame" "functionName"])]
                                      (if (str/blank? fn-name) "(anonymous)" fn-name))])
                                 nodes))
            counts (frequencies (map #(get id->fn % "(unknown)") samples))
            top (->> counts (sort-by (comp - val)) (take 5)
                     (mapv (fn [[fn-name n]] {"fn" fn-name "samples" n})))
            dur-ms (js/Number (.toFixed (/ (- (or (get prof "endTime") 0) (or (get prof "startTime") 0)) 1000) 1))]
        (c/emit-json! {"profiles" (count files) "nodes" (count nodes) "samples" (count samples)
                       "duration_ms" dur-ms "top_functions" top})))))

(defn- run-seq [base reqs]
  (p/loop [rem-qs reqs acc []]
    (if-let [{:keys [method path headers body]} (first rem-qs)]
      (let [opts (cond-> {:method method :headers (or headers {})}
                   (some? body) (assoc :body body))]
        (p/let [r (js/fetch (str base path) (clj->js opts))
                txt (.text r)
                ct (str/trim (first (str/split (or (.get (.-headers r) "content-type") "") #";")))]
          (p/recur (rest rem-qs)
                   (conj acc {"method" method "path" path "status" (.-status r)
                              "contentType" ct "bodySha256" (c/sha256-hex (c/normalize-body txt))}))))
      acc)))

(defn- probe-record-replay! []
  (let [b1 "http://127.0.0.1:8926"
        b2 "http://127.0.0.1:8927"
        c1 (c/start-app start-sh 8926 "/tmp/rr1.json")]
    (p/let [res1 (c/with-finally
                  (p/let [h1 (c/wait-ready (str b1 "/") 8000)
                          f (c/parse-form h1)
                          reqs [{:method "GET" :path "/"}
                                {:method "POST" :path (or (:action f) "/bookings")
                                 :headers {"content-type" "application/x-www-form-urlencoded"}
                                 :body (if f (c/build-body f "rr-1" 0) "")}
                                {:method "GET" :path "/"}
                                {:method "GET" :path "/nonexistent-replay-check"}]
                          rec1 (run-seq b1 reqs)]
                    {:reqs reqs :rec1 rec1})
                  (fn [] (c/stop-app! c1)))
            c2 (c/start-app start-sh 8927 "/tmp/rr2.json")
            rec2 (c/with-finally
                  (p/let [_ (c/wait-ready (str b2 "/") 8000)]
                    (run-seq b2 (:reqs res1)))
                  (fn [] (c/stop-app! c2)))
            rec1 (:rec1 res1)
            matches (count (filter (fn [[a b]]
                                     (and (= (get a "status") (get b "status"))
                                          (= (get a "contentType") (get b "contentType"))
                                          (= (get a "bodySha256") (get b "bodySha256"))))
                                   (map vector rec1 rec2)))]
      (c/emit-json! {"recorded" (count rec1) "replayed_matches" matches
                     "deterministic" (= matches (count rec1)) "exchanges" rec1}))))

(defn- probe-api-spec! []
  (let [base "http://127.0.0.1:8928"
        proc (c/start-app start-sh 8928 "/tmp/apispec.json")]
    (c/with-finally
     (p/let [h0 (c/wait-ready (str base "/") 8000)
             g0 (js/fetch (str base "/"))
             t0 (.text g0)
             ct0 (str/lower-case (or (.get (.-headers g0) "content-type") ""))
             nf (js/fetch (str base "/nonexistent-contract-route"))
             _ (.text nf)
             f (c/parse-form h0)
             act (or (:action f) "/bookings")
             bad (js/fetch (str base act) #js {:method "POST" :headers #js {"content-type" "application/json"} :body "{bad-json"})
             _ (.text bad)
             meth (js/fetch (str base "/") #js {:method "DELETE"})
             _ (.text meth)
             checks [{"name" "GET / returns 200" "ok" (= 200 (.-status g0))}
                     {"name" "GET / content-type text/html" "ok" (str/includes? ct0 "text/html")}
                     {"name" "GET / valid HTML document" "ok" (.test (js/RegExp. "<!doctype html|<html" "i") t0)}
                     {"name" "GET unknown route returns 404" "ok" (= 404 (.-status nf))}
                     {"name" "GET / exposes POST HTML form" "ok" (boolean f)}
                     {"name" "Malformed JSON POST returns 4xx" "ok" (and (>= (.-status bad) 400) (< (.-status bad) 500))}
                     {"name" "DELETE / rejected with 4xx" "ok" (and (>= (.-status meth) 400) (< (.-status meth) 500))}]
             passed (count (filter #(get % "ok") checks))]
       (c/emit-json! {"total" (count checks) "passed" passed "checks" checks}))
     (fn [] (c/stop-app! proc)))))

(defn- probe-logs! []
  (let [base "http://127.0.0.1:8929"
        proc (c/start-app start-sh 8929 "/tmp/logs.json" {:stdio ["ignore" "pipe" "pipe"]})
        out-buf (atom "")
        err-buf (atom "")]
    (.on (.-stdout proc) "data" #(swap! out-buf str %))
    (.on (.-stderr proc) "data" #(swap! err-buf str %))
    (p/let [_ (c/with-finally
               (p/let [h (c/wait-ready (str base "/") 8000)
                       f (c/parse-form h)
                       r1 (js/fetch (str base "/nonexistent-log-probe"))
                       _ (.text r1)
                       _ (when f
                           (p/let [r2 (js/fetch (str base (:action f))
                                                #js {:method "POST"
                                                     :headers #js {"content-type" "application/x-www-form-urlencoded"}
                                                     :body (c/build-body f "log-1" 0)})]
                             (.text r2)))
                       _ (.setTimeout timers 200)]
                 nil)
               (fn [] (c/stop-app! proc)))
            out-lines (vec (remove str/blank? (str/split-lines @out-buf)))
            err-lines (vec (remove str/blank? (str/split-lines @err-buf)))
            uncaught? (.test (js/RegExp. "UnhandledPromiseRejection|uncaughtException|ReferenceError|TypeError|SyntaxError" "i")
                             (str @out-buf "\n" @err-buf))]
      (c/emit-json! {"stdout_lines" (count out-lines) "stderr_lines" (count err-lines)
                     "uncaught_errors" uncaught?
                     "stdout_sample" (vec (take 10 out-lines))
                     "stderr_sample" (vec (take 10 err-lines))}))))

(defn- probe-chaos! []
  (let [port 8930
        base (str "http://127.0.0.1:" port)
        df "/tmp/chaos.json"
        proc-atom (atom (c/start-app start-sh port df))]
    (c/with-finally
     (p/let [_ (c/wait-ready (str base "/") 8000)
             resets (p/loop [i 0 n 0]
                      (if (>= i 5)
                        n
                        (p/let [ok? (js/Promise.
                                     (fn [resolve]
                                       (let [s (.createConnection net #js {:host "127.0.0.1" :port port})]
                                         (.on s "connect"
                                              (fn []
                                                (.write s "POST /bookings HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 4096\r\n\r\npartial")
                                                (js/setTimeout (fn [] (.destroy s) (resolve true)) 20)))
                                         (.on s "error" (fn [] (resolve false))))))]
                          (p/recur (inc i) (if ok? (inc n) n)))))
             r-after (js/fetch (str base "/"))
             _ (.text r-after)
             after-reset (.-status r-after)
             sig (p/loop [k 0 survived 0 intact true]
                   (if (>= k 3)
                     {:survived survived :intact intact}
                     (p/let [_ (js/Promise. (fn [resolve]
                                              (.once @proc-atom "exit" (fn [] (resolve nil)))
                                              (.kill @proc-atom "SIGKILL")))
                             _ (reset! proc-atom (c/start-app start-sh port df))
                             _ (c/wait-ready (str base "/") 8000)
                             ok? (if (.existsSync fs df)
                                   (try (js/JSON.parse (.readFileSync fs df "utf8")) true (catch :default _ false))
                                   true)]
                       (p/recur (inc k) (inc survived) (and intact ok?)))))]
       (c/emit-json! {"tcp_resets_injected" resets "status_after_resets" after-reset
                      "sigkill_cycles" 3 "sigkills_survived" (:survived sig)
                      "json_intact" (:intact sig)}))
     (fn [] (c/stop-app! @proc-atom)))))

(defn- probe-tap! [port]
  (let [p (js/Number (or port 8901))
        proc (c/start-app start-sh p "/tmp/tap-c.json")]
    (c/with-finally
     (p/let [_ (c/wait-ready (str "http://127.0.0.1:" p "/") 8000)
             snaps (c/snap-http (str "http://127.0.0.1:" p))]
       (c/emit-json! {"target" "compose" "snaps" snaps}))
     (fn [] (c/stop-app! proc)))))

(defn- free-port []
  (js/Promise.
   (fn [resolve reject]
     (let [srv (.createServer net)]
       (.on srv "error" reject)
       (.listen srv 0 "127.0.0.1"
                (fn []
                  (let [p (.-port (.address srv))]
                    (.close srv (fn [] (resolve p))))))))))

(defn- probe-blind! [dir req-path req-body]
  (p/let [port (free-port)
          proc (c/start-app (.join path dir "start.sh") port (.join path dir "probe-data.json")
                            {:stdio ["ignore" "pipe" "pipe"]})]
    (c/with-finally
     (p/let [base (str "http://127.0.0.1:" port)
             home (c/wait-ready (str base "/") 8000)
             {:keys [path body ctype]}
             (if (= "@booking-form" req-path)
               (assoc (c/resolve-booking-form home req-body)
                      :ctype "application/x-www-form-urlencoded")
               {:path req-path
                :body req-body
                :ctype (if (str/starts-with? (str/trim (str req-body)) "{")
                         "application/json"
                         "application/x-www-form-urlencoded")})
             res (js/fetch (str base path) #js {:method "POST" :headers #js {"content-type" ctype} :body body})
             txt (.text res)]
       (c/emit-json! {"path" path "body" body "http_status" (.-status res) "response_text" txt}))
     (fn [] (c/stop-app! proc)))))

(defn -main [& [probe-name arg1 arg2 arg3]]
  (-> (case probe-name
        "net" (probe-net!)
        "ro" (probe-ro! arg1)
        "proc" (probe-proc!)
        "latency" (probe-latency!)
        "restore" (probe-restore!)
        "fuzz" (probe-fuzz!)
        "property" (probe-property!)
        "mutation" (probe-mutation!)
        "benchmark" (probe-benchmark!)
        "load" (probe-load!)
        "perf" (probe-perf!)
        "profile" (probe-profile!)
        "record-replay" (probe-record-replay!)
        "api-spec" (probe-api-spec!)
        "logs" (probe-logs!)
        "chaos" (probe-chaos!)
        "tap-compose" (probe-tap! arg1)
        "blind-probe" (probe-blind! arg1 arg2 arg3)
        (throw (js/Error. (str "unknown pre-build probe: " probe-name))))
      (p/catch (fn [e]
                 (js/console.error (or (.-stack e) (str e)))
                 (.exit js/process 1)))))
