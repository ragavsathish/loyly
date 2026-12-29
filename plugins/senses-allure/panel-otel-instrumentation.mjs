import { metrics } from '@opentelemetry/api';
import { OTLPMetricExporter } from '@opentelemetry/exporter-metrics-otlp-http';
import { OTLPTraceExporter } from '@opentelemetry/exporter-trace-otlp-http';
import { HttpInstrumentation } from '@opentelemetry/instrumentation-http';
import { resourceFromAttributes } from '@opentelemetry/resources';
import { PeriodicExportingMetricReader } from '@opentelemetry/sdk-metrics';
import { NodeSDK } from '@opentelemetry/sdk-node';

const { OTLP_RECEIVER: endpoint, CANDIDATE_SHA256: candidateSha, PROBE_RUN_ID: probeRunId } = process.env;
if (!endpoint || !candidateSha || !probeRunId) {
  throw new Error('missing telemetry probe binding');
}

const bookingRouteRe = /^\/(?:api\/)?(?:bookings|standing-slots)(?:\?|$)/;
let bookingsCounter = null;

const isBookingPost = (req) => req.method === 'POST' && bookingRouteRe.test(req.url || '');

const sdk = new NodeSDK({
  resource: resourceFromAttributes({
    'service.name': 'loyly-booking-candidate',
    'candidate.sha256': candidateSha,
    'probe.run_id': probeRunId,
    'process.pid': process.pid,
  }),
  traceExporter: new OTLPTraceExporter({ url: `${endpoint}/v1/traces` }),
  metricReaders: [
    new PeriodicExportingMetricReader({
      exporter: new OTLPMetricExporter({ url: `${endpoint}/v1/metrics` }),
      exportIntervalMillis: 1000,
    }),
  ],
  instrumentations: [
    new HttpInstrumentation({
      requestHook: (_span, request) => {
        if (!bookingsCounter || !isBookingPost(request)) return;
        bookingsCounter.add(1, { 'http.request.method': 'POST', 'http.route': (request.url || '').split('?')[0] });
      },
    }),
  ],
});

sdk.start();
bookingsCounter = metrics.getMeter('loyly-panel').createCounter('loyly.booking.request', {
  description: 'Instrumented candidate booking requests',
  unit: '{request}',
});
