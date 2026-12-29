(ns loyly.panel.runtime
  "Stack-independent runtime diagnostic panel worker: observes procfs RSS/threads,
  HTTP request timing, optional JVM JFR recordings, and exports OTLP metrics."
  (:require ["@opentelemetry/exporter-metrics-otlp-http" :as otlp-metrics]
            ["@opentelemetry/resources" :as otel-res]
            ["@opentelemetry/sdk-metrics" :as sdk-metrics]
            ["node:crypto" :as crypto]
            ["node:fs" :as fs]
            ["node:fs/promises" :as fsp]
            ["node:http" :as http]
            ["node:path" :as path]
            [clojure.string :as str]
            [loyly.panel.candidate :as cand]
            [promesa.core :as p]))

(def ^:private out-dir "/out")
(def ^:private base-url "http://127.0.0.1:8903")

(defn- read-stream-body [req]
  (js/Promise.
   (fn [resolve reject]
     (let [chunks #js []]
       (.on req "data" #(.push chunks %))
       (.on req "end" #(resolve (.toString (js/Buffer.concat chunks))))
       (.on req "error" reject)))))

(defn- child-pids
  ([pid] (child-pids pid (atom #{})))
  ([pid seen-atom]
   (if (or (contains? @seen-atom pid) (not (.existsSync fs (str "/proc/" pid))))
     (p/resolved @seen-atom)
     (do
       (swap! seen-atom conj pid)
       (p/let [raw (p/catch (.readFile fsp (str "/proc/" pid "/task/" pid "/children") "utf8") (fn [_] ""))
               trimmed (str/trim (str raw))
               children (if (str/blank? trimmed) [] (mapv js/Number (str/split trimmed #"\s+")))]
         (p/loop [rem-pids children]
           (if-let [c (first rem-pids)]
             (p/let [_ (child-pids c seen-atom)] (p/recur (rest rem-pids)))
             @seen-atom)))))))

(defn- proc-field [status-text field-name]
  (some-> (re-find (js/RegExp. (str "^" field-name ":\\s*(\\d+)") "m") status-text)
          second
          js/Number))

(defn- read-proc-row [child]
  (p/let [st (p/catch (.readFile fsp (str "/proc/" child "/status") "utf8") (fn [_] ""))]
    (when-not (str/blank? st)
      (p/let [exe (p/catch (.readlink fsp (str "/proc/" child "/exe")) (fn [_] nil))]
        {"pid" child "executable" exe
         "rss_bytes" (* (or (proc-field st "VmRSS") 0) 1024)
         "threads" (or (proc-field st "Threads") 0)
         "voluntary_context_switches" (or (proc-field st "voluntary_ctxt_switches") 0)}))))

(defn- proc-snapshot [pid]
  (p/let [pids (child-pids pid)
          rows (p/all (map read-proc-row (sort pids)))
          valid-rows (vec (remove nil? rows))]
    (when (empty? valid-rows)
      (throw (js/Error. "candidate process has no readable procfs snapshot")))
    {"at" (js/Date.now) "processes" valid-rows
     "rss_bytes" (reduce + 0 (map #(get % "rss_bytes") valid-rows))
     "threads" (reduce + 0 (map #(get % "threads") valid-rows))}))

(defn- start-metrics-receiver [exports]
  (let [receiver (.createServer
                  http
                  (fn [req res]
                    (if (and (= "POST" (.-method req)) (= "/v1/metrics" (.-url req)))
                      (-> (read-stream-body req)
                          (p/then (fn [raw]
                                    (swap! exports conj (js->clj (js/JSON.parse raw)))
                                    (.writeHead res 200 #js {"content-type" "application/json"})
                                    (.end res "{}"))))
                      (do (.writeHead res 404) (.end res)))))]
    (p/then (js/Promise. (fn [done] (.listen receiver 0 "127.0.0.1" done)))
            (fn [] {:receiver receiver :url (str "http://127.0.0.1:" (.-port (.address receiver)) "/v1/metrics")}))))

(defn- record-panel-metrics! [provider {:keys [probe after response-obs jfr-obs]}]
  (let [meter (.getMeter provider "loyly.panel.runtime")
        attrs #js {"http.request.method" (get probe "method")
                   "url.path" (get probe "path")
                   "runtime.kind" (if jfr-obs "jvm" "native-or-other")}]
    (.record (.createGauge meter "loyly.panel.process.rss" #js {:unit "By"}) (get after "rss_bytes") attrs)
    (.record (.createGauge meter "loyly.panel.process.threads" #js {:unit "{thread}"}) (get after "threads") attrs)
    (.record (.createGauge meter "loyly.panel.http.duration" #js {:unit "ms"}) (get response-obs "elapsed_ms") attrs)
    (when (get jfr-obs "bytes")
      (.record (.createGauge meter "loyly.panel.jvm.jfr.bytes" #js {:unit "By"}) (get jfr-obs "bytes") attrs))))

(defn- has-three-metrics? [entry]
  (let [sms (mapcat #(or (get % "scopeMetrics") []) (or (get entry "resourceMetrics") []))]
    (boolean (some #(>= (count (or (get % "metrics") [])) 3) sms))))

(defn- export-panel-metrics [{:keys [config uuid after] :as opts}]
  (let [exports (atom [])]
    (p/let [{:keys [receiver url]} (start-metrics-receiver exports)
            OTLPMetricExporter (.-OTLPMetricExporter otlp-metrics)
            resourceFromAttributes (.-resourceFromAttributes otel-res)
            MeterProvider (.-MeterProvider sdk-metrics)
            PeriodicExportingMetricReader (.-PeriodicExportingMetricReader sdk-metrics)
            provider (MeterProvider.
                      #js {:resource (resourceFromAttributes
                                      #js {"service.name" "loyly-panel-runtime-probe"
                                           "candidate.sha256" (get config "candidate_sha256")
                                           "probe.run_id" uuid "measurement.source" "panel-vm-procfs"
                                           "process.pid" (get-in after ["processes" 0 "pid"])})
                           :readers #js [(PeriodicExportingMetricReader.
                                          #js {:exporter (OTLPMetricExporter. #js {:url url})
                                               :exportIntervalMillis 60000})]})]
      (p/finally
       (p/do (record-panel-metrics! provider opts) (.forceFlush provider))
       (fn [] (p/let [_ (.shutdown provider)] (js/Promise. (fn [done] (.close receiver done))))))
      (let [payload (some #(when (has-three-metrics? %) %) @exports)]
        (when-not payload (throw (js/Error. "OTLP exporter produced no process metrics")))
        (let [file (str (.randomUUID crypto) "-attachment.otlp.json")]
          (p/then (cand/write-json-file! (.join path out-dir file) payload) (constantly file)))))))

(defn- issue-pinned-http-probe [probe]
  (let [began (js/Date.now)
        jbody (get probe "json_body")
        init (cond-> {"method" (get probe "method")}
               jbody (assoc "headers" {"content-type" "application/json"}
                            "body" (js/JSON.stringify (clj->js jbody))))]
    (p/let [res (js/fetch (str base-url (get probe "path")) (clj->js init))
            txt (.text res)
            prefix (subs txt 0 (min 1024 (count txt)))
            row {"method" (get probe "method") "path" (get probe "path")
                 "status" (.-status res) "expected_status" (get probe "expected_status")
                 "elapsed_ms" (- (js/Date.now) began) "body_prefix" prefix}]
      (when (not= (.-status res) (get probe "expected_status"))
        (throw (js/Error. (str "HTTP " (.-status res) ", expected " (get probe "expected_status") ": " prefix))))
      row)))

(defn- detect-java-jfr [snap jfr-file]
  (when-let [java-proc (some #(when (re-find #"/java$" (str (get % "executable"))) %)
                             (get snap "processes"))]
    {"pid" (get java-proc "pid") "kind" "jvm" "capture" "startup-options" "file" jfr-file}))

(defn- run-runtime-probe! [{:keys [step candidate-sha probe jfr-file jfr-opt record state]}]
  (let [{:keys [server-atom output-atom before-atom after-atom resp-atom jfr-atom]} state]
    (p/let [_ (step "Verify the read-only candidate digest"
                    #(when-not (= (cand/tree-digest "/candidate" "impl") candidate-sha)
                       (throw (js/Error. "mounted candidate differs from the pinned digest"))))
            java-opts (str/join " " (remove str/blank? [(aget (.-env js/process) "JAVA_TOOL_OPTIONS") jfr-opt]))
            srv (cand/launch-candidate {:candidate "/candidate" :out out-dir :port 8903
                                        :env {"LOYLY_DATA" record "LOYLY_DATA_FILE" record
                                              "JAVA_TOOL_OPTIONS" java-opts}})
            _ (do (reset! server-atom srv)
                  (.on (.-stdout srv) "data" #(swap! output-atom str (.toString %)))
                  (.on (.-stderr srv) "data" #(swap! output-atom str (.toString %))))
            _ (step "Start a private candidate copy and observe HTTP readiness"
                    #(cand/wait-for-http @server-atom base-url output-atom))
            snap-before (step "Capture candidate process tree before workload"
                              #(proc-snapshot (.-pid @server-atom)))
            _ (do (reset! before-atom snap-before)
                  (when-let [jfr (detect-java-jfr snap-before jfr-file)] (reset! jfr-atom jfr)))
            obs (step "Issue the pinned public HTTP request" #(issue-pinned-http-probe probe))
            _ (reset! resp-atom obs)
            snap-after (step "Capture candidate process tree after workload"
                             #(proc-snapshot (.-pid @server-atom)))]
      (reset! after-atom snap-after))))

(defn- capture-jfr-on-stop! [{:keys [step server-atom jfr-atom failure-atom]}]
  (p/let [_ (cand/stop-server! @server-atom 10000)]
    (when @jfr-atom
      (p/catch
       (step "Verify the JVM dumped a nonempty JFR recording"
             #(p/let [sz (.-size (.stat fsp (get @jfr-atom "file")))]
                (swap! jfr-atom assoc "bytes" sz)
                (when (<= sz 0) (throw (js/Error. "JFR recording is empty")))))
       (fn [err]
         (when-not @failure-atom (reset! failure-atom (str (or (.-stack err) err)))))))))

(defn- write-runtime-report! [{:keys [config uuid started candidate-sha steps state]}]
  (let [{:keys [output-atom before-atom after-atom resp-atom jfr-atom failure-atom otlp-file-atom]} state
        failure @failure-atom
        after @after-atom
        resp @resp-atom
        jfr @jfr-atom
        out-tail (let [s @output-atom] (subs s (max 0 (- (count s) 4096))))
        evidence (str (.randomUUID crypto) "-attachment.json")
        attachments (cond-> [{"name" "VM process and HTTP observations"
                              "source" evidence "type" "application/json"}]
                      @otlp-file-atom (conj {"name" "Panel-observed OTLP process metrics"
                                             "source" @otlp-file-atom "type" "application/json"})
                      (get jfr "bytes") (conj {"name" "Java Flight Recorder"
                                               "source" (str uuid "-attachment.jfr")
                                               "type" "application/octet-stream"}))]
    (p/let [_ (cand/write-json-file! (.join path out-dir evidence)
                                     {"candidate_sha256" candidate-sha "probe_run_id" uuid
                                      "source" "panel-vm-procfs" "request" resp
                                      "before" @before-atom "after" after "jfr" jfr
                                      "output" out-tail "failure" failure})
            result (cand/write-allure-result!
                    out-dir
                    {:uuid uuid :name "Candidate runtime profile around a public request"
                     :full-name (str "loyly.panel.runtime." (get config "item"))
                     :lifecycle "pre-production" :technique (get config "technique") :tool (get config "tool")
                     :status (if failure "failed" "passed") :start started :stop (js/Date.now)
                     :message (or failure
                                  (str "HTTP " (get resp "status") "; observed "
                                       (count (get after "processes")) " candidate process(es), "
                                       (get after "rss_bytes") " RSS bytes"
                                       (when jfr ", JFR captured") "."))
                     :labels [{"name" "feature" "value" (get config "feature")}
                              {"name" "story" "value" "Runtime profile for one public request"}
                              {"name" "tag" "value" (str "@item-" (get config "item"))}]
                     :parameters [{"name" "candidate_sha256" "value" candidate-sha}]
                     :steps @steps :attachments attachments})]
      (println (js/JSON.stringify
                (clj->js {"status" (get result "status") "candidate_sha256" candidate-sha
                          "request" resp "runtime" (if jfr "jvm" "native-or-other")})))
      (when failure (set! (.-exitCode js/process) 1)))))

(defn -main [& _]
  (let [uuid (.randomUUID crypto)
        started (js/Date.now)
        {:keys [steps step]} (cand/make-stepper)
        state {:server-atom (atom nil) :output-atom (atom "") :before-atom (atom nil)
               :after-atom (atom nil) :resp-atom (atom nil) :jfr-atom (atom nil)
               :failure-atom (atom nil) :otlp-file-atom (atom nil)}]
    (p/let [config (cand/read-json-file (.join path out-dir "config.json"))
            candidate-sha (get config "candidate_sha256")
            probe (or (get config "probe") {"method" "GET" "path" "/" "expected_status" 200})
            jfr-file (.join path out-dir (str uuid "-attachment.jfr"))
            jfr-opt (str "-XX:StartFlightRecording=name=loyly-" uuid
                         ",settings=profile,filename=" jfr-file ",dumponexit=true,disk=true")
            _ (p/finally
               (p/catch
                (run-runtime-probe! {:step step :candidate-sha candidate-sha :probe probe
                                     :jfr-file jfr-file :jfr-opt jfr-opt
                                     :record (.join path out-dir "record.json") :state state})
                (fn [err] (reset! (:failure-atom state) (str (or (.-stack err) err)))))
               #(capture-jfr-on-stop! (assoc state :step step)))
            _ (when (and @(:after-atom state) @(:resp-atom state))
                (p/catch
                 (p/let [f (step "Export panel-observed process metrics as OTLP JSON"
                                 #(export-panel-metrics
                                   {:config config :uuid uuid :probe probe
                                    :after @(:after-atom state) :response-obs @(:resp-atom state)
                                    :jfr-obs @(:jfr-atom state)}))]
                   (reset! (:otlp-file-atom state) f))
                 (fn [err]
                   (when-not @(:failure-atom state)
                     (reset! (:failure-atom state) (str (or (.-stack err) err)))))))]
      (write-runtime-report! {:config config :uuid uuid :started started
                              :candidate-sha candidate-sha :steps steps :state state}))))
