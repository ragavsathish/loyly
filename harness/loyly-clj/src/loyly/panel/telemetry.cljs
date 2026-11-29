(ns loyly.panel.telemetry
  "Specialist OpenTelemetry panel worker: instruments a fresh candidate copy,
  confirms one durable booking, verifies candidate-bound OTLP spans and metrics,
  and writes Allure evidence."
  (:require ["node:crypto" :as crypto]
            ["node:http" :as http]
            ["node:path" :as path]
            ["node:timers/promises" :as timers]
            [loyly.panel.candidate :as cand]
            [promesa.core :as p]))

(def ^:private out-dir "/out")
(def ^:private base-url "http://127.0.0.1:8902")

(defn- read-stream-body [req]
  (js/Promise.
   (fn [resolve reject]
     (let [chunks #js []]
       (.on req "data" #(.push chunks %))
       (.on req "end" #(resolve (.toString (js/Buffer.concat chunks))))
       (.on req "error" reject)))))

(defn- resource-attrs [resource]
  (into {}
        (map (fn [entry]
               [(get entry "key")
                (or (get-in entry ["value" "stringValue"])
                    (get-in entry ["value" "intValue"]))])
             (or (get resource "attributes") []))))

(defn- start-otlp-receiver [events-atom]
  (let [srv (.createServer
             http
             (fn [req res]
               (let [url (.-url req)]
                 (if (and (= "POST" (.-method req))
                          (or (= "/v1/traces" url) (= "/v1/metrics" url)))
                   (-> (read-stream-body req)
                       (p/then (fn [raw]
                                 (swap! events-atom conj {"path" url "body" (js->clj (js/JSON.parse raw))})
                                 (.writeHead res 200 #js {"content-type" "application/json"})
                                 (.end res "{}"))))
                   (do (.writeHead res 404) (.end res))))))]
    (p/then (js/Promise. (fn [done] (.listen srv 0 "127.0.0.1" done)))
            (fn [] {:server srv :port (.-port (.address srv))}))))

(defn -main [& _]
  (let [uuid (.randomUUID crypto)
        started (js/Date.now)
        events (atom [])
        {:keys [steps step]} (cand/make-stepper)
        server-atom (atom nil)
        stderr-atom (atom "")
        observed-atom (atom {})
        bookings-path-atom (atom "/api/bookings")
        failure-atom (atom nil)]
    (p/let [config (cand/read-json-file (.join path out-dir "config.json"))
            candidate-sha (get config "candidate_sha256")
            {:keys [server port]} (start-otlp-receiver events)
            record (.join path out-dir "record.json")
            _ (p/finally
               (p/catch
                (p/do
                  (when-not (= (cand/tree-digest "/candidate" "impl") candidate-sha)
                    (throw (js/Error. "Mounted candidate differs from the bound source digest")))
                  (let [srv (cand/launch-candidate
                             {:candidate "/candidate" :out out-dir :port 8902
                              :node-options "--experimental-loader=/worker/node_modules/@opentelemetry/instrumentation/hook.mjs --import=/worker/panel-otel-instrumentation.mjs"
                              :env {"LOYLY_DATA" record
                                    "LOYLY_DATA_FILE" record
                                    "CANDIDATE_SHA256" candidate-sha
                                    "PROBE_RUN_ID" uuid
                                    "OTLP_RECEIVER" (str "http://127.0.0.1:" port)}})]
                    (reset! server-atom srv)
                    (.on (.-stderr srv) "data" (fn [chunk] (swap! stderr-atom str chunk))))
                  (step "Start instrumented candidate and local OTLP receiver in isolated room"
                        #(p/do
                           (cand/wait-for-http @server-atom base-url stderr-atom)
                           (p/let [{:keys [bookings-path]} (cand/discover-candidate-api base-url)]
                             (reset! bookings-path-atom bookings-path))))
                  (step "Confirm one durable booking and all three derived views"
                        (fn []
                          (p/let [resource (cand/discover-booking-resource base-url "8")
                                  res (js/fetch (str base-url @bookings-path-atom)
                                                #js {:method "POST"
                                                     :headers #js {"content-type" "application/json"}
                                                     :body (js/JSON.stringify
                                                            (clj->js {"household" "Probe-17"
                                                                      "resource" resource
                                                                      "weekday" "Tuesday"
                                                                      "start" "17:00"}))})
                                  body (p/then (.json res) js->clj)
                                  views (cand/read-derived-views base-url)
                                  stored (cand/read-json-file record)
                                  booking (get body "booking")
                                  rec (or (get booking "recurrence") (when booking "weekly"))
                                  view-counts (into {} (map (fn [k] [k (count (get views k))])
                                                            ["postedList" "heaterSchedule" "invoicingSignals"]))
                                  obs {"status" (.-status res)
                                       "recurrence" rec
                                       "bookingId" (get booking "id")
                                       "storedCount" (count (or (get stored "bookings") []))
                                       "viewCounts" view-counts
                                       "processPid" (.-pid @server-atom)}]
                            (reset! observed-atom obs)
                            (when (or (not= 201 (get obs "status"))
                                      (not= "weekly" (get obs "recurrence"))
                                      (not= 1 (get obs "storedCount"))
                                      (some #(not= 1 %) (vals view-counts)))
                              (throw (js/Error. (str "booking observation failed: "
                                                     (js/JSON.stringify (clj->js obs)))))))))
                  (step "Receive candidate-bound OTLP booking span and metric"
                        (fn []
                          (p/let [_ (.setTimeout timers 6000)
                                  ev @events
                                  spans (for [e ev :when (= "/v1/traces" (get e "path"))
                                              rs (or (get-in e ["body" "resourceSpans"]) [])
                                              ss (or (get rs "scopeSpans") [])
                                              sp (or (get ss "spans") [])]
                                          {:span sp :resource (resource-attrs (get rs "resource"))})
                                  metrics (for [e ev :when (= "/v1/metrics" (get e "path"))
                                                rm (or (get-in e ["body" "resourceMetrics"]) [])
                                                sm (or (get rm "scopeMetrics") [])
                                                m (or (get sm "metrics") [])]
                                            {:metric m :resource (resource-attrs (get rm "resource"))})
                                  pid (.-pid @server-atom)
                                  bound? (fn [{:keys [resource]}]
                                           (and (= (get resource "candidate.sha256") candidate-sha)
                                                (= (get resource "probe.run_id") uuid)
                                                (= (js/Number (get resource "process.pid")) pid)))
                                  booking-span (some (fn [{:keys [span] :as entry}]
                                                       (when (and (bound? entry)
                                                                  (= "POST" (get span "name"))
                                                                  (some (fn [a]
                                                                          (and (= "url.path" (get a "key"))
                                                                               (= @bookings-path-atom
                                                                                  (get-in a ["value" "stringValue"]))))
                                                                        (or (get span "attributes") [])))
                                                         entry))
                                                     spans)
                                  booking-metric (some (fn [{:keys [metric] :as entry}]
                                                         (when (and (bound? entry)
                                                                    (= "loyly.booking.request" (get metric "name"))
                                                                    (some (fn [pt]
                                                                            (>= (js/Number (or (get pt "asInt")
                                                                                               (get pt "asDouble") 0))
                                                                                1))
                                                                          (or (get-in metric ["sum" "dataPoints"]) [])))
                                                           entry))
                                                       metrics)]
                            (swap! observed-atom assoc
                                   "spans" (count spans)
                                   "metricRows" (count metrics)
                                   "traceExports" (count (filter #(= "/v1/traces" (get % "path")) ev))
                                   "metricExports" (count (filter #(= "/v1/metrics" (get % "path")) ev)))
                            (when-not (and booking-span booking-metric)
                              (throw (js/Error. (str "candidate-bound booking span or metric missing: "
                                                     (js/JSON.stringify (clj->js @observed-atom))))))))))
                (fn [err]
                  (reset! failure-atom (or (.-stack err) (str err)))))
               (fn []
                 (p/let [_ (cand/stop-server! @server-atom)]
                   (.close server))))
            failure @failure-atom
            evidence-file (str (.randomUUID crypto) "-attachment.json")
            _ (cand/write-json-file! (.join path out-dir evidence-file)
                                     {"candidate_sha256" candidate-sha
                                      "observation" @observed-atom
                                      "events" @events
                                      "failure" failure})
            result {"uuid" uuid
                    "name" "Instrumented booking emits bound OpenTelemetry span and metric"
                    "fullName" "loyly.booking-core.01-003.otel-panel"
                    "historyId" "loyly.booking-core.01-003.otel-panel"
                    "testCaseId" "loyly.booking-core.01-003.otel-panel"
                    "status" (if failure "failed" "passed")
                    "stage" "finished"
                    "start" started
                    "stop" (js/Date.now)
                    "statusDetails" {"message" (or failure
                                                   "Observed candidate-bound OTLP trace span and booking request metric for a durable standing booking.")}
                    "labels" [{"name" "lifecycle" "value" "pre-production"}
                              {"name" "technique" "value" "tracing"}
                              {"name" "tool" "value" "OpenTelemetry"}
                              {"name" "feature" "value" "Booking core"}
                              {"name" "story" "value" "Confirming a standing slot emits candidate-bound telemetry"}
                              {"name" "tag" "value" "@item-01-003"}]
                    "parameters" [{"name" "candidate_sha256" "value" candidate-sha}]
                    "steps" @steps
                    "attachments" [{"name" "OpenTelemetry OTLP trace and metric capture"
                                    "source" evidence-file
                                    "type" "application/json"}]}]
      (cand/write-json-file! (.join path out-dir (str uuid "-result.json")) result)
      (println (js/JSON.stringify (clj->js {"status" (get result "status") "observation" @observed-atom})))
      (when failure (set! (.-exitCode js/process) 1)))))
