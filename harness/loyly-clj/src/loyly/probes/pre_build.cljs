(ns loyly.probes.pre-build
  "ClojureScript container probes for pre-production measurements (.cljs under nbb).
   Replaces all inline JS strings in loyly.measure-allure and loyly.measure-extended."
  (:require ["fast-check" :as fc]
            ["node:fs" :as fs]
            ["node:net" :as net]
            ["node:path" :as path]
            ["node:timers/promises" :as timers]
            [clojure.string :as str]
            [loyly.probes.common :as c]
            [loyly.probes.pre-build.load :as load-p]
            [loyly.probes.pre-build.mutation :as mut-p]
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

(defn- select-combos [selects]
  (if (empty? selects)
    [{}]
    (let [[h & t] selects
          limit (if (empty? t) 7 4)
          rest-combos (select-combos t)]
      (vec (take 32 (for [v (take limit (:opts h))
                          r rest-combos]
                      (assoc r (:name h) v)))))))

(defn- build-combo-params [inputs target marker combo]
  (let [params (js/URLSearchParams.)]
    (doseq [{:keys [name type value]} inputs]
      (.set params name (cond
                          (= name target) marker
                          (not (str/blank? value)) value
                          (= type "time") "17:00"
                          :else marker)))
    (doseq [[k v] combo] (.set params k v))
    params))

(defn- find-persisted-combo [{:keys [base f target marker df]}]
  (p/loop [combos (select-combos (:selects f))]
    (if-let [combo (first combos)]
      (let [params (build-combo-params (:inputs f) target marker combo)]
        (p/let [r (js/fetch (str base (:action f))
                            #js {:method "POST"
                                 :headers #js {"content-type" "application/x-www-form-urlencoded"}
                                 :body (.toString params)})
                _ (.text r)
                body (p/then (js/fetch (str base "/")) #(.text %))]
          (if (and (str/includes? body marker) (.existsSync fs df))
            {:saved true :chosen combo :post-status (.-status r)}
            (p/recur (rest combos)))))
      {:saved false})))

(defn- probe-restore! []
  (let [base "http://127.0.0.1:8912"
        df "/tmp/restore-probe.json"
        marker "restore-42"
        proc-atom (atom (c/start-app start-sh 8912 df))]
    (c/with-finally
     (p/let [html (c/wait-ready (str base "/") 8000)
             f (or (c/parse-form html) (throw (js/Error. "no HTML form discovered on /")))
             saved (find-persisted-combo {:base base :f f :target (c/marker-input-name (:inputs f))
                                          :marker marker :df df})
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

(defn- fuzz-cases [act xss]
  [["POST" act {"content-type" "application/json"} "{not-json"]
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
   ["GET" (str "/?q=" (js/encodeURIComponent xss)) {} nil]])

(defn- probe-fuzz! []
  (let [base "http://127.0.0.1:8913"
        proc (c/start-app start-sh 8913 "/tmp/fuzz.json")
        xss "<script>alert(1)</script>"]
    (c/with-finally
     (p/let [h0 (c/wait-ready (str base "/") 8000)
             act (or (:action (c/parse-form h0)) "/bookings")
             cases (fuzz-cases act xss)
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

(defn- run-property-step [{:keys [base f df counters]} item]
  (p/let [r (js/fetch (str base (:action f))
                      #js {:method "POST"
                           :headers #js {"content-type" "application/x-www-form-urlencoded"}
                           :body (c/build-body f (str "prop-" (.-marker item)) (.-seed item))})
          _ (.text r)
          g (js/fetch (str base "/"))
          _ (.text g)
          r-bad? (>= (.-status r) 500)
          g-ok? (= 200 (.-status g))]
    (when (.existsSync fs df) (js/JSON.parse (.readFileSync fs df "utf8")))
    (swap! counters (fn [m]
                      (-> m
                          (update :ops inc)
                          (update :json-ok inc)
                          (update :five-xx (if r-bad? inc identity))
                          (update :get-ok (if g-ok? inc identity)))))
    (and (not r-bad?) g-ok?)))

(defn- probe-property! []
  (let [base "http://127.0.0.1:8921"
        df "/tmp/prop.json"
        proc (c/start-app start-sh 8921 df)
        counters (atom {:ops 0 :five-xx 0 :json-ok 0 :get-ok 0})]
    (c/with-finally
     (p/let [html (c/wait-ready (str base "/") 8000)
             f (or (c/parse-form html) (throw (js/Error. "no form")))
             cmd-arb (.record fc #js {:marker (.stringMatching fc #"^[a-z0-9-]{2,12}$")
                                      :seed (.nat fc #js {:max 1000})})
             env {:base base :f f :df df :counters counters}
             prop (.asyncProperty fc (.array fc cmd-arb #js {:minLength 3 :maxLength 6})
                                  (fn [seq-js]
                                    (p/loop [xs (array-seq seq-js)]
                                      (if-let [item (first xs)]
                                        (p/let [ok? (run-property-step env item)]
                                          (if ok? (p/recur (rest xs)) false))
                                        true))))
             _ (.assert fc prop #js {:seed 42 :numRuns 8})
             {:keys [ops five-xx json-ok get-ok]} @counters]
       (c/emit-json! {"engine" "fast-check" "seed" 42 "operations" ops
                      "five_xx" five-xx "get_ok" get-ok "json_valid_steps" json-ok
                      "alive" (nil? (.-exitCode proc))}))
     (fn [] (c/stop-app! proc)))))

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
        "latency" (load-p/probe-latency!)
        "restore" (probe-restore!)
        "fuzz" (probe-fuzz!)
        "property" (probe-property!)
        "mutation" (mut-p/probe-mutation!)
        "benchmark" (load-p/probe-benchmark!)
        "load" (load-p/probe-load!)
        "perf" (load-p/probe-perf!)
        "profile" (load-p/probe-profile!)
        "record-replay" (load-p/probe-record-replay!)
        "api-spec" (probe-api-spec!)
        "logs" (probe-logs!)
        "chaos" (load-p/probe-chaos!)
        "tap-compose" (probe-tap! arg1)
        "blind-probe" (probe-blind! arg1 arg2 arg3)
        (throw (js/Error. (str "unknown pre-build probe: " probe-name))))
      (p/catch (fn [e]
                 (js/console.error (or (.-stack e) (str e)))
                 (.exit js/process 1)))))
