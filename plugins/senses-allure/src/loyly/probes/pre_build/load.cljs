(ns loyly.probes.pre-build.load
  "Latency, benchmark, load, perf, CPU profile, record-replay, and chaos probes for loyly.probes.pre-build."
  (:require ["autocannon$default" :as autocannon]
            ["node:fs" :as fs]
            ["node:net" :as net]
            [clojure.string :as str]
            [loyly.probes.common :as c]
            [promesa.core :as p]))

(def ^:private start-sh "/tmp/run/start.sh")

(defn- percentile-ms [samples q]
  (if (seq samples)
    (let [idx (min (dec (count samples)) (int (js/Math.floor (* (dec (count samples)) q))))]
      (js/Number (.toFixed (nth samples idx) 2)))
    0))

(defn- fetch-latency-sample [url]
  (let [t0 (.now js/performance)]
    (p/catch
     (p/let [r (js/fetch url)
             _ (.text r)
             dt (- (.now js/performance) t0)
             st (.-status r)]
       {:dt dt :ok? (and (>= st 200) (< st 500))})
     (fn [_] {:dt nil :ok? false}))))

(defn probe-latency! []
  (let [url "http://127.0.0.1:8911/"
        proc (c/start-app start-sh 8911 "/tmp/lat.json")]
    (c/with-finally
     (p/let [_ (c/wait-ready url 8000)
             res (p/loop [i 0 samples [] ok 0 errs 0]
                   (if (>= i 50)
                     {:samples (vec (sort samples)) :ok ok :errs errs}
                     (p/let [{:keys [dt ok?]} (fetch-latency-sample url)]
                       (p/recur (inc i)
                                (if dt (conj samples dt) samples)
                                (if ok? (inc ok) ok)
                                (if ok? errs (inc errs))))))
             s (:samples res)]
       (c/emit-json! {"requests" 50 "ok" (:ok res) "errors" (:errs res)
                      "min_ms" (percentile-ms s 0) "p50_ms" (percentile-ms s 0.5)
                      "p95_ms" (percentile-ms s 0.95) "p99_ms" (percentile-ms s 0.99)
                      "max_ms" (percentile-ms s 1)}))
     (fn [] (c/stop-app! proc)))))

(defn- run-autocannon [opts]
  (js/Promise.
   (fn [resolve reject]
     (autocannon opts (fn [err res]
                        (if err (reject err) (resolve res)))))))

(defn probe-benchmark! []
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

(defn probe-load! []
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

(defn- fetch-n-times [url n]
  (p/loop [i 0]
    (when (< i n)
      (p/let [r (js/fetch url) _ (.text r)]
        (p/recur (inc i))))))

(defn probe-perf! []
  (let [url "http://127.0.0.1:8924/"
        t0 (.now js/performance)
        proc (c/start-app start-sh 8924 "/tmp/perf.json")]
    (c/with-finally
     (p/let [h (c/wait-ready url 8000)
             cold-ms (js/Number (.toFixed (- (.now js/performance) t0) 1))
             idle-rss (c/rss-kb (.-pid proc))
             _ (fetch-n-times url 50)]
       (c/emit-json! {"cold_start_ms" cold-ms "idle_rss_kb" idle-rss
                      "post_load_rss_kb" (c/rss-kb (.-pid proc))
                      "payload_bytes" (.byteLength js/Buffer h "utf8")}))
     (fn [] (c/stop-app! proc)))))

(defn- summarize-cpuprofile [files]
  (let [prof (js->clj (js/JSON.parse (.readFileSync fs (str "/tmp/prof/" (first files)) "utf8")))
        nodes (or (get prof "nodes") [])
        samples (or (get prof "samples") [])
        id->fn (into {} (map (fn [n]
                               (let [fn-name (get-in n ["callFrame" "functionName"])]
                                 [(get n "id") (if (str/blank? fn-name) "(anonymous)" fn-name)]))
                             nodes))
        counts (frequencies (map #(get id->fn % "(unknown)") samples))
        top (->> counts (sort-by (comp - val)) (take 5)
                 (mapv (fn [[fn-name n]] {"fn" fn-name "samples" n})))
        dur-ms (js/Number (.toFixed (/ (- (or (get prof "endTime") 0) (or (get prof "startTime") 0)) 1000) 1))]
    {"profiles" (count files) "nodes" (count nodes) "samples" (count samples)
     "duration_ms" dur-ms "top_functions" top}))

(defn probe-profile! []
  (.mkdirSync fs "/tmp/prof" #js {:recursive true})
  (let [url "http://127.0.0.1:8925/"
        proc (c/start-app start-sh 8925 "/tmp/prof.json"
                          {:extra-env {"NODE_OPTIONS" "--cpu-prof --cpu-prof-dir=/tmp/prof"}})]
    (p/let [_ (c/with-finally
               (p/do (c/wait-ready url 8000) (fetch-n-times url 100) nil)
               (fn [] (c/stop-app! proc)))
            files (->> (array-seq (.readdirSync fs "/tmp/prof"))
                       (filter #(str/ends-with? % ".cpuprofile"))
                       sort vec)]
      (when (empty? files) (throw (js/Error. "no .cpuprofile emitted")))
      (c/emit-json! (summarize-cpuprofile files)))))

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

(defn- exchange-match? [[a b]]
  (and (= (get a "status") (get b "status"))
       (= (get a "contentType") (get b "contentType"))
       (= (get a "bodySha256") (get b "bodySha256"))))

(defn probe-record-replay! []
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
                  (p/do (c/wait-ready (str b2 "/") 8000) (run-seq b2 (:reqs res1)))
                  (fn [] (c/stop-app! c2)))
            rec1 (:rec1 res1)
            matches (count (filter exchange-match? (map vector rec1 rec2)))]
      (c/emit-json! {"recorded" (count rec1) "replayed_matches" matches
                     "deterministic" (= matches (count rec1)) "exchanges" rec1}))))

(defn- inject-partial-tcp-reset [port]
  (js/Promise.
   (fn [resolve]
     (let [s (.createConnection net #js {:host "127.0.0.1" :port port})]
       (.on s "connect"
            (fn []
              (.write s "POST /bookings HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 4096\r\n\r\npartial")
              (js/setTimeout (fn [] (.destroy s) (resolve true)) 20)))
       (.on s "error" (fn [] (resolve false)))))))

(defn- inject-resets [port n]
  (p/loop [i 0 ok 0]
    (if (>= i n)
      ok
      (p/let [hit? (inject-partial-tcp-reset port)]
        (p/recur (inc i) (if hit? (inc ok) ok))))))

(defn- json-file-intact? [df]
  (if (.existsSync fs df)
    (try (js/JSON.parse (.readFileSync fs df "utf8")) true (catch :default _ false))
    true))

(defn- run-sigkill-cycles [{:keys [proc-atom port base df n]}]
  (p/loop [k 0 survived 0 intact true]
    (if (>= k n)
      {:survived survived :intact intact}
      (p/let [_ (js/Promise. (fn [resolve]
                               (.once @proc-atom "exit" (fn [] (resolve nil)))
                               (.kill @proc-atom "SIGKILL")))
              _ (reset! proc-atom (c/start-app start-sh port df))
              _ (c/wait-ready (str base "/") 8000)]
        (p/recur (inc k) (inc survived) (and intact (json-file-intact? df)))))))

(defn probe-chaos! []
  (let [port 8930
        base (str "http://127.0.0.1:" port)
        df "/tmp/chaos.json"
        proc-atom (atom (c/start-app start-sh port df))]
    (c/with-finally
     (p/let [_ (c/wait-ready (str base "/") 8000)
             resets (inject-resets port 5)
             r-after (js/fetch (str base "/"))
             _ (.text r-after)
             sig (run-sigkill-cycles {:proc-atom proc-atom :port port :base base :df df :n 3})]
       (c/emit-json! {"tcp_resets_injected" resets "status_after_resets" (.-status r-after)
                      "sigkill_cycles" 3 "sigkills_survived" (:survived sig)
                      "json_intact" (:intact sig)}))
     (fn [] (c/stop-app! @proc-atom)))))
