// src/instrumentation.ts
import { WebTracerProvider } from '@opentelemetry/sdk-trace-web'
import { BatchSpanProcessor } from '@opentelemetry/sdk-trace-base'
import { OTLPTraceExporter } from '@opentelemetry/exporter-trace-otlp-http'
import { FetchInstrumentation } from '@opentelemetry/instrumentation-fetch'
import { DocumentLoadInstrumentation } from '@opentelemetry/instrumentation-document-load'
import { registerInstrumentations } from '@opentelemetry/instrumentation'
import { Resource } from '@opentelemetry/resources'
import { SEMRESATTRS_SERVICE_NAME, SEMRESATTRS_SERVICE_VERSION }
  from '@opentelemetry/semantic-conventions'
import { ZoneContextManager } from '@opentelemetry/context-zone'
import { W3CTraceContextPropagator } from '@opentelemetry/core'
import { context, propagation, trace } from '@opentelemetry/api'

// ─────────────────────────────────────────────────────────────────────
// Why ZoneContextManager?
//
// OpenTelemetry's context (which active span am I in?) must survive across
// async boundaries: Promise callbacks, setTimeout, event handlers.
// In a browser, these async operations cross "zones" — execution contexts
// that the runtime does not automatically link.
//
// ZoneContextManager uses zone.js to patch every async primitive (Promise,
// setTimeout, XHR events, etc.) and propagate the OTel context through them.
// Without it: a fetch call started inside a span would lose the span context
// by the time the .then() callback runs, creating broken traces with orphaned spans.
//
// Alternative: AsyncLocalStorageContextManager — works in Node.js but NOT
// in browsers (no AsyncLocalStorage in browser JS). ZoneContextManager is
// the correct choice for browser-side OTel.
// ─────────────────────────────────────────────────────────────────────
const provider = new WebTracerProvider({
  resource: new Resource({
    [SEMRESATTRS_SERVICE_NAME]: 'flashcore-store',
    [SEMRESATTRS_SERVICE_VERSION]: '1.0.0',
    // environment tag lets you filter frontend traces from backend traces
    // in the same Tempo instance during mixed-environment debugging.
    'deployment.environment': import.meta.env.MODE,
  }),
})

// BatchSpanProcessor: accumulates spans in memory and sends them in batches
// to the OTel Collector, not one HTTP request per span. This is critical for
// performance — a user clicking around rapidly could generate 50 spans/minute.
// Sending 50 individual HTTP requests per minute for telemetry is unacceptable.
//
// maxExportBatchSize: 512 spans per batch (default).
// scheduledDelayMillis: flush every 5 seconds even if batch is not full.
provider.addSpanProcessor(
  new BatchSpanProcessor(
    new OTLPTraceExporter({
      // This must point to the OTel Collector's HTTP OTLP endpoint.
      // The Vite proxy does NOT forward this path — the collector must be
      // accessible directly or via a dedicated proxy path.
      // In production, put the collector behind the same CDN/load balancer
      // as the app to avoid CORS issues.
      url: import.meta.env.VITE_OTEL_COLLECTOR_URL
        ?? '<http://localhost:4318/v1/traces>',
    }),
    {
      maxExportBatchSize: 512,
      scheduledDelayMillis: 5000,
      // exportTimeoutMillis: don't let a slow collector block the browser.
      // After 10 seconds, the export times out and spans are dropped silently.
      // Dropped telemetry is acceptable; hanging the browser is not.
      exportTimeoutMillis: 10_000,
    }
  )
)

// W3CTraceContextPropagator: injects `traceparent` headers into outgoing
// fetch calls. This is what links frontend spans to backend spans in Tempo.
// When the frontend makes a fetch('/api/orders'), the traceparent header
// carries the active span's trace ID. The Spring API Gateway reads this
// header and creates a child span, linking the entire request chain:
// Browser → Gateway → Order Service → PostgreSQL Shard
propagation.setGlobalPropagator(new W3CTraceContextPropagator())

provider.register({
  contextManager: new ZoneContextManager(),
})

// FetchInstrumentation: patches window.fetch to automatically:
//   1. Create a child span for every fetch call
//   2. Inject the traceparent header into the request
//   3. Record the HTTP method, URL, and status code on the span
//
// propagateTraceHeaderCorsUrls: the API gateway URL must be listed here.
// CORS preflight requests do not carry custom headers unless the server
// explicitly allows them via Access-Control-Allow-Headers. The Spring
// Gateway config in Chapter 4 allows the `traceparent` header.
registerInstrumentations({
  instrumentations: [
    new FetchInstrumentation({
      propagateTraceHeaderCorsUrls: [
        /http:\\/\\/localhost:8080.*/,
        /https:\\/\\/api\\.flashcore\\.io.*/,
      ],
      // clearTimingResources: clears the PerformanceResourceTiming entries
      // after recording them to prevent memory leaks from large resource lists.
      clearTimingResources: true,
    }),
    // DocumentLoadInstrumentation: records the browser's Navigation Timing API
    // metrics as a span: DNS lookup, TCP connect, TLS handshake, TTFB,
    // DOM interactive, DOM complete. Essential for understanding real-user
    // page load performance beyond what Lighthouse synthetic tests show.
    new DocumentLoadInstrumentation(),
  ],
})

// Export the tracer so application code can create manual spans
// for custom user interaction events (add-to-cart, checkout-started).
export const tracer = trace.getTracer('flashcore-store', '1.0.0')

// Helper: create a manual span for a user interaction, execute the callback
// inside it, and end the span when the callback resolves or rejects.
// Usage: await withSpan('add-to-cart', { productId }, () => addToCart(id))
export async function withSpan<T>(
  name: string,
  attributes: Record<string, string | number | boolean>,
  fn: () => Promise<T>
): Promise<T> {
  const span = tracer.startSpan(name, { attributes })
  // context.with() makes this span the "active" span for the duration of fn().
  // Without this, any child spans created inside fn() would not be parented
  // to this span because they'd read from the default (empty) active context.
  return context.with(trace.setSpan(context.active(), span), async () => {
    try {
      const result = await fn()
      span.setStatus({ code: 1 }) // SpanStatusCode.OK = 1
      return result
    } catch (error) {
      span.setStatus({
        code: 2, // SpanStatusCode.ERROR = 2
        message: error instanceof Error ? error.message : 'Unknown error',
      })
      span.recordException(error as Error)
      throw error
    } finally {
      span.end()
    }
  })
}