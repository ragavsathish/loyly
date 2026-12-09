import * as squint_core from 'squint-cljs/core.js';
import { metrics } from '@opentelemetry/api';
import { OTLPMetricExporter } from '@opentelemetry/exporter-metrics-otlp-http';
import { OTLPTraceExporter } from '@opentelemetry/exporter-trace-otlp-http';
import { HttpInstrumentation } from '@opentelemetry/instrumentation-http';
import { resourceFromAttributes } from '@opentelemetry/resources';
import { PeriodicExportingMetricReader } from '@opentelemetry/sdk-metrics';
import { NodeSDK } from '@opentelemetry/sdk-node';
var env = process.env;
var endpoint = env.OTLP_RECEIVER;
var candidate_sha = env.CANDIDATE_SHA256;
var probe_run_id = env.PROBE_RUN_ID;
if (((squint_core.not(endpoint)) || (((squint_core._EQ_("", endpoint)) || (((squint_core.not(candidate_sha)) || (((squint_core._EQ_("", candidate_sha)) || (((squint_core.not(probe_run_id)) || (squint_core._EQ_("", probe_run_id)))))))))))) {
throw (new Error("missing telemetry probe binding"))};
var bookings_counter = squint_core.atom(null);
var booking_route_re = /^\/(?:api\/)?(?:bookings|standing-slots)(?:\?|$)/;
var sdk = (new NodeSDK(({"resource": resourceFromAttributes(({"service.name": "loyly-booking-candidate", "candidate.sha256": candidate_sha, "probe.run_id": probe_run_id, "process.pid": process.pid})), "traceExporter": (new OTLPTraceExporter(({"url": `${endpoint??''}${"/v1/traces"}`}))), "metricReaders": [(new PeriodicExportingMetricReader(({"exporter": (new OTLPMetricExporter(({"url": `${endpoint??''}${"/v1/metrics"}`}))), "exportIntervalMillis": 1000})))], "instrumentations": [(new HttpInstrumentation(({"requestHook": (function (_span, request) {
const url_1 = (() => {
const or_2_3 = request.url;
if (squint_core.truth_(or_2_3)) {
return or_2_3} else {
return ""};

})();
if (squint_core.truth_(((("POST" === request.method)) && (booking_route_re.test(url_1))))) {
const route_4 = url_1.split("?")[0];
const counter_5 = squint_core.deref(bookings_counter);
if (squint_core.truth_(counter_5)) {
return counter_5.add(1, ({"http.request.method": "POST", "http.route": route_4}));
};
};

})})))]})));
sdk.start();
squint_core.reset_BANG_(bookings_counter, metrics.getMeter("loyly-panel").createCounter("loyly.booking.request", ({"description": "Instrumented candidate booking requests", "unit": "{request}"})));
