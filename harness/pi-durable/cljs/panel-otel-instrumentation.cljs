(ns panel-otel-instrumentation
  "OpenTelemetry Node SDK preload for specialist panel telemetry probes.
   Authored in Clojure and compiled with squint-cljs to panel-otel-instrumentation.mjs."
  (:require ["@opentelemetry/api" :refer [metrics]]
            ["@opentelemetry/exporter-metrics-otlp-http" :refer [OTLPMetricExporter]]
            ["@opentelemetry/exporter-trace-otlp-http" :refer [OTLPTraceExporter]]
            ["@opentelemetry/instrumentation-http" :refer [HttpInstrumentation]]
            ["@opentelemetry/resources" :refer [resourceFromAttributes]]
            ["@opentelemetry/sdk-metrics" :refer [PeriodicExportingMetricReader]]
            ["@opentelemetry/sdk-node" :refer [NodeSDK]]))

(def ^:private env (.-env js/process))
(def ^:private endpoint (.-OTLP_RECEIVER env))
(def ^:private candidate-sha (.-CANDIDATE_SHA256 env))
(def ^:private probe-run-id (.-PROBE_RUN_ID env))

(when (or (not endpoint) (= "" endpoint)
          (not candidate-sha) (= "" candidate-sha)
          (not probe-run-id) (= "" probe-run-id))
  (throw (js/Error. "missing telemetry probe binding")))

(def ^:private bookings-counter (atom nil))

(def ^:private booking-route-re #"^\/(?:api\/)?(?:bookings|standing-slots)(?:\?|$)")

(def ^:private sdk
  (NodeSDK.
   {:resource (resourceFromAttributes
               {"service.name" "loyly-booking-candidate"
                "candidate.sha256" candidate-sha
                "probe.run_id" probe-run-id
                "process.pid" (.-pid js/process)})
    :traceExporter (OTLPTraceExporter. {:url (str endpoint "/v1/traces")})
    :metricReaders [(PeriodicExportingMetricReader.
                     {:exporter (OTLPMetricExporter. {:url (str endpoint "/v1/metrics")})
                      :exportIntervalMillis 1000})]
    :instrumentations [(HttpInstrumentation.
                        {:requestHook
                         (fn [_span request]
                           (let [url (or (.-url request) "")]
                             (when (and (= "POST" (.-method request))
                                        (.test booking-route-re url))
                               (let [route (aget (.split url "?") 0)
                                     counter @bookings-counter]
                                 (when counter
                                   (.add counter 1 {"http.request.method" "POST"
                                                    "http.route" route}))))))})]}))

(.start sdk)

(reset! bookings-counter
        (-> (.getMeter metrics "loyly-panel")
            (.createCounter "loyly.booking.request"
                            {:description "Instrumented candidate booking requests"
                             :unit "{request}"})))
