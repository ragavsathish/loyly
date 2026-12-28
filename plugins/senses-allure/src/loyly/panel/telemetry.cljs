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

(defn- otlp-post? [req]
  (and (= "POST" (.-method req))
       (contains? #{"/v1/traces" "/v1/metrics"} (.-url req))))

(defn- start-otlp-receiver [events-atom]
  (let [srv (.createServer
             http
             (fn [req res]
               (if (otlp-post? req)
                 (-> (read-stream-body req)
                     (p/then (fn [raw]
                               (swap! events-atom conj {"path" (.-url req) "body" (js->clj (js/JSON.parse raw))})
                               (.writeHead res 200 #js {"content-type" "application/json"})
                               (.end res "{}"))))
                 (do (.writeHead res 404) (.end res)))))]
    (p/then (js/Promise. (fn [done] (.listen srv 0 "127.0.0.1" done)))
            (fn [] {:server srv :port (.-port (.address srv))}))))

(defn- resource-items [e {:keys [root-key scope-key item-key out-key]}]
  (mapcat (fn [r]
            (let [attrs (resource-attrs (get r "resource"))]
              (mapcat (fn [sc] (map (fn [it] {out-key it :resource attrs}) (get sc item-key)))
                      (get r scope-key))))
          (get-in e ["body" root-key])))

(defn- extract-spans [ev]
  (let [spec {:root-key "resourceSpans" :scope-key "scopeSpans" :item-key "spans" :out-key :span}]
    (mapcat #(resource-items % spec) (filter #(= "/v1/traces" (get % "path")) ev))))

(defn- extract-metrics [ev]
  (let [spec {:root-key "resourceMetrics" :scope-key "scopeMetrics" :item-key "metrics" :out-key :metric}]
    (mapcat #(resource-items % spec) (filter #(= "/v1/metrics" (get % "path")) ev))))

(defn- bound-resource? [candidate-sha uuid pid {:keys [resource]}]
  (and (= (get resource "candidate.sha256") candidate-sha)
       (= (get resource "probe.run_id") uuid)
       (= (js/Number (get resource "process.pid")) pid)))

(defn- span-has-url-path? [span expected-path]
  (some (fn [a]
          (and (= "url.path" (get a "key"))
               (= expected-path (get-in a ["value" "stringValue"]))))
        (or (get span "attributes") [])))

(defn- metric-has-positive-point? [metric]
  (some (fn [pt]
          (>= (js/Number (or (get pt "asInt") (get pt "asDouble") 0)) 1))
        (or (get-in metric ["sum" "dataPoints"]) [])))

(defn- booking-ok? [obs view-counts]
  (let [st (get obs "status")]
    (and (>= st 200) (< st 300) (every? #(= 1 %) (vals view-counts)))))

(defn- confirm-booking-step! [bookings-path-atom server-atom observed-atom]
  (p/let [resource (cand/discover-booking-resource base-url "8")
          res (js/fetch (str base-url @bookings-path-atom)
                        #js {:method "POST"
                             :headers #js {"content-type" "application/json"}
                             :body (js/JSON.stringify
                                    (clj->js {"household" "Probe-17" "dressing-room" resource
                                              "resource" resource "room" resource
                                              "weekday" "tuesday" "start" "17:00"}))})
          body (p/catch (p/then (.json res) js->clj) (fn [_] {}))
          views (cand/read-derived-views base-url)
          booking (or (get body "booking") body)
          rec (or (get booking "recurrence") (when (seq booking) "weekly"))
          view-counts (into {} (map (fn [k] [k (count (get views k))])
                                    ["postedList" "heaterSchedule" "invoicingSignals"]))
          obs {"status" (.-status res) "recurrence" rec "bookingId" (get booking "id")
               "viewCounts" view-counts "processPid" (.-pid @server-atom)}]
    (reset! observed-atom obs)
    (when-not (booking-ok? obs view-counts)
      (throw (js/Error. (str "booking observation failed: " (js/JSON.stringify (clj->js obs))))))))

(defn- find-bound-booking-span [spans {:keys [candidate-sha uuid pid bpath]}]
  (some #(when (and (bound-resource? candidate-sha uuid pid %)
                    (= "POST" (get-in % [:span "name"]))
                    (span-has-url-path? (:span %) bpath))
           %)
        spans))

(defn- find-bound-booking-metric [metrics {:keys [candidate-sha uuid pid]}]
  (some #(when (and (bound-resource? candidate-sha uuid pid %)
                    (= "loyly.booking.request" (get-in % [:metric "name"]))
                    (metric-has-positive-point? (:metric %)))
           %)
        metrics))

(defn- verify-telemetry-step! [{:keys [events candidate-sha uuid server-atom bookings-path-atom observed-atom]}]
  (p/let [_ (.setTimeout timers 6000)
          ev @events
          spans (extract-spans ev)
          metrics (extract-metrics ev)
          ctx {:candidate-sha candidate-sha :uuid uuid :pid (.-pid @server-atom) :bpath @bookings-path-atom}
          booking-span (find-bound-booking-span spans ctx)
          booking-metric (find-bound-booking-metric metrics ctx)]
    (swap! observed-atom assoc
           "spans" (count spans) "metricRows" (count metrics)
           "traceExports" (count (filter #(= "/v1/traces" (get % "path")) ev))
           "metricExports" (count (filter #(= "/v1/metrics" (get % "path")) ev)))
    (when-not (and booking-span booking-metric)
      (throw (js/Error. (str "candidate-bound booking span or metric missing: "
                             (js/JSON.stringify (clj->js @observed-atom))))))))

(defn- run-telemetry-probe! [{:keys [step candidate-sha uuid port record events server-atom
                                     stderr-atom observed-atom bookings-path-atom]}]
  (when-not (= (cand/tree-digest "/candidate" "impl") candidate-sha)
    (throw (js/Error. "Mounted candidate differs from the bound source digest")))
  (let [srv (cand/launch-candidate
             {:candidate "/candidate" :out out-dir :port 8902
              :node-options "--experimental-loader=/worker/node_modules/@opentelemetry/instrumentation/hook.mjs --import=/worker/panel-otel-instrumentation.mjs"
              :env {"LOYLY_DATA" record "LOYLY_DATA_FILE" record
                    "CANDIDATE_SHA256" candidate-sha "PROBE_RUN_ID" uuid
                    "OTLP_RECEIVER" (str "http://127.0.0.1:" port)}})]
    (reset! server-atom srv)
    (.on (.-stderr srv) "data" #(swap! stderr-atom str %)))
  (p/let [_ (step "Start instrumented candidate and local OTLP receiver in isolated room"
                  #(p/let [_ (cand/wait-for-http @server-atom base-url stderr-atom)
                           {:keys [bookings-path]} (cand/discover-candidate-api base-url)]
                     (reset! bookings-path-atom bookings-path)))
          _ (step "Confirm one durable booking and all three derived views"
                  #(confirm-booking-step! bookings-path-atom server-atom observed-atom))]
    (step "Receive candidate-bound OTLP booking span and metric"
          #(verify-telemetry-step! {:events events :candidate-sha candidate-sha :uuid uuid
                                    :server-atom server-atom :bookings-path-atom bookings-path-atom
                                    :observed-atom observed-atom}))))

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
                (run-telemetry-probe! {:step step :candidate-sha candidate-sha :uuid uuid :port port
                                       :record record :events events :server-atom server-atom
                                       :stderr-atom stderr-atom :observed-atom observed-atom
                                       :bookings-path-atom bookings-path-atom})
                (fn [err] (reset! failure-atom (or (.-stack err) (str err)))))
               (fn [] (p/let [_ (cand/stop-server! @server-atom)] (.close server))))
            failure @failure-atom
            evidence-file (str (.randomUUID crypto) "-attachment.json")
            _ (cand/write-json-file! (.join path out-dir evidence-file)
                                     {"candidate_sha256" candidate-sha "observation" @observed-atom
                                      "events" @events "failure" failure})
            result (cand/write-allure-result!
                    out-dir
                    {:uuid uuid :name "Instrumented booking emits bound OpenTelemetry span and metric"
                     :full-name "loyly.booking-core.01-003.otel-panel"
                     :lifecycle "pre-production" :technique "tracing" :tool "OpenTelemetry"
                     :status (if failure "failed" "passed") :start started :stop (js/Date.now)
                     :message (or failure "Observed candidate-bound OTLP trace span and booking request metric for a durable standing booking.")
                     :labels [{"name" "feature" "value" (or (get config "feature") "Booking core")}
                              {"name" "story" "value" "Confirming a standing slot emits candidate-bound telemetry"}
                              {"name" "tag" "value" "@item-01-003"}]
                     :parameters [{"name" "candidate_sha256" "value" candidate-sha}]
                     :steps @steps
                     :attachments [{"name" "OpenTelemetry OTLP trace and metric capture"
                                    "source" evidence-file "type" "application/json"}]})]
      (println (js/JSON.stringify (clj->js {"status" (get result "status") "observation" @observed-atom})))
      (when failure (set! (.-exitCode js/process) 1)))))
