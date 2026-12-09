(ns loyly.probes.oci
  "ClojureScript OCI deploy/release container probes (.cljs under nbb).
   Replaces all inline JS OCI probe strings in loyly.measure-allure and loyly.measure-extended."
  (:require ["node:fs" :as fs]
            ["node:net" :as net]
            ["node:timers/promises" :as timers]
            [clojure.string :as str]
            [loyly.probes.common :as c]
            [promesa.core :as p]))

(def ^:private app-start "/app/start.sh")

(defn- probe-smoke! [port]
  (let [p (js/Number (or port 8901))
        st (.readFileSync fs "/proc/self/status" "utf8")
        cap-eff (c/proc-field st "CapEff")
        uid (if (fn? (.-getuid js/process)) (.getuid js/process) -1)
        has-report (.existsSync fs "/cycle/allure-report")
        scores-sha (c/sha256-hex (.readFileSync fs "/cycle/scores.json"))
        results-count (count (filter #(str/ends-with? % "-result.json")
                                     (array-seq (.readdirSync fs "/cycle/allure-results"))))
        proc (c/start-app app-start p "/tmp/smoke.json")]
    (c/with-finally
     (p/let [body (p/catch (c/wait-ready (str "http://127.0.0.1:" p "/") 8000) (fn [_] nil))]
       (c/emit-json! {"uid" uid "capEff" cap-eff "hasReport" has-report
                      "scoresSha" scores-sha "resultsCount" results-count
                      "httpStatus" (if body 200 0) "bodyLen" (if body (count body) 0)}))
     (fn [] (c/stop-app! proc)))))

(defn- probe-workload-health! [port]
  (let [p (js/Number (or port 8901))
        url (str "http://127.0.0.1:" p "/")
        t0 (.now js/performance)
        proc (c/start-app app-start p "/tmp/wh.json")]
    (p/let [_ (c/wait-ready url 8000)
            ready-ms (js/Number (.toFixed (- (.now js/performance) t0) 1))
            live-ok (p/loop [i 0 ok 0]
                      (if (>= i 5)
                        ok
                        (p/let [r (js/fetch url)
                                _ (.text r)
                                _ (.setTimeout timers 150)]
                          (p/recur (inc i) (if (= 200 (.-status r)) (inc ok) ok)))))
            t-stop (.now js/performance)
            exit-info (js/Promise.
                       (fn [resolve]
                         (let [done (atom false)
                               fin (fn [m] (when (compare-and-set! done false true) (resolve m)))]
                           (.once proc "exit" (fn [code sig] (fin {:code code :sig sig})))
                           (.kill proc "SIGTERM")
                           (js/setTimeout #(fin {:code -1 :sig "TIMEOUT"}) 4000))))]
      (c/emit-json! {"ready_ms" ready-ms "liveness_ok" live-ok "liveness_total" 5
                     "graceful_stop_ms" (js/Number (.toFixed (- (.now js/performance) t-stop) 1))
                     "exit_code" (:code exit-info) "exit_signal" (:sig exit-info)}))))

(defn- probe-recovery! [port]
  (let [p (js/Number (or port 8901))
        base (str "http://127.0.0.1:" p)
        df "/tmp/rec.json"
        marker "sigkill-99"
        proc-atom (atom (c/start-app app-start p df))]
    (c/with-finally
     (p/let [html (c/wait-ready (str base "/") 8000)
             f (c/parse-form html)
             _ (when-not f (throw (js/Error. "no form")))
             saved? (p/loop [i 0]
                      (if (>= i 16)
                        false
                        (p/let [r (js/fetch (str base (:action f))
                                            #js {:method "POST"
                                                 :headers #js {"content-type" "application/x-www-form-urlencoded"}
                                                 :body (c/build-body f marker i)})
                                _ (.text r)
                                h (p/then (js/fetch (str base "/")) #(.text %))]
                          (if (and (str/includes? h marker) (.existsSync fs df))
                            true
                            (p/recur (inc i))))))
             _ (when-not saved? (throw (js/Error. "marker not saved")))
             sha-before (c/sha256-hex (.readFileSync fs df))
             _ (js/Promise. (fn [resolve]
                              (.once @proc-atom "exit" (fn [] (resolve nil)))
                              (.kill @proc-atom "SIGKILL")))
             _ (reset! proc-atom (c/start-app app-start p df))
             h2 (c/wait-ready (str base "/") 8000)
             sha-after (c/sha256-hex (.readFileSync fs df))]
       (c/emit-json! {"marker" marker "saved" true "recovered" (str/includes? h2 marker)
                      "sha_match" (= sha-before sha-after) "data_sha256" sha-after}))
     (fn [] (try (.kill @proc-atom "SIGKILL") (catch :default _ nil))))))

(defn- probe-metrics! [port]
  (let [p (js/Number (or port 8901))
        url (str "http://127.0.0.1:" p "/")
        proc (c/start-app app-start p "/tmp/met.json")]
    (c/with-finally
     (p/let [_ (c/wait-ready url 8000)
             _ (p/loop [i 0]
                 (when (< i 30)
                   (p/let [r (js/fetch url) _ (.text r)] (p/recur (inc i)))))
             st (.readFileSync fs (str "/proc/" (.-pid proc) "/status") "utf8")
             fds (count (array-seq (.readdirSync fs (str "/proc/" (.-pid proc) "/fd"))))]
       (c/emit-json! {"vm_rss" (c/proc-field st "VmRSS")
                      "vm_size" (c/proc-field st "VmSize")
                      "threads" (js/Number (or (not-empty (c/proc-field st "Threads")) "0"))
                      "open_fds" fds
                      "voluntary_ctxt_switches" (js/Number (or (not-empty (c/proc-field st "voluntary_ctxt_switches")) "0"))
                      "nonvoluntary_ctxt_switches" (js/Number (or (not-empty (c/proc-field st "nonvoluntary_ctxt_switches")) "0"))}))
     (fn [] (c/stop-app! proc)))))

(defn- probe-network-connectivity! [port]
  (let [p (js/Number (or port 8901))
        url (str "http://127.0.0.1:" p "/")
        proc (c/start-app app-start p "/tmp/nc.json")]
    (c/with-finally
     (p/let [_ (c/wait-ready url 8000)
             tcp-ok (js/Promise.
                     (fn [resolve]
                       (let [s (.createConnection net #js {:host "127.0.0.1" :port p})]
                         (.on s "connect" (fn [] (.destroy s) (resolve true)))
                         (.on s "error" (fn [] (resolve false))))))
             http-res (js/fetch url)
             _ (.text http-res)
             http-status (.-status http-res)
             ext-blocked (js/Promise.
                          (fn [resolve]
                            (let [s (.createConnection net #js {:host "1.1.1.1" :port 443 :timeout 1500})]
                              (.on s "connect" (fn [] (.destroy s) (resolve false)))
                              (.on s "error" (fn [] (resolve true)))
                              (.on s "timeout" (fn [] (.destroy s) (resolve true))))))]
       (c/emit-json! {"port" p "loopback_tcp" tcp-ok "http_status" http-status
                      "external_egress_blocked" ext-blocked}))
     (fn [] (c/stop-app! proc)))))

(defn- probe-tap! [port]
  (let [p (js/Number (or port 8901))
        proc (c/start-app app-start p "/tmp/tap-o.json")]
    (c/with-finally
     (p/let [_ (c/wait-ready (str "http://127.0.0.1:" p "/") 8000)
             snaps (c/snap-http (str "http://127.0.0.1:" p))]
       (c/emit-json! {"target" "oci" "snaps" snaps}))
     (fn [] (c/stop-app! proc)))))

(defn -main [& [probe-name port]]
  (-> (case probe-name
        "smoke" (probe-smoke! port)
        "workload-health" (probe-workload-health! port)
        "recovery" (probe-recovery! port)
        "metrics" (probe-metrics! port)
        "network-connectivity" (probe-network-connectivity! port)
        "tap-oci" (probe-tap! port)
        (throw (js/Error. (str "unknown OCI probe: " probe-name))))
      (p/catch (fn [e]
                 (js/console.error (or (.-stack e) (str e)))
                 (.exit js/process 1)))))
