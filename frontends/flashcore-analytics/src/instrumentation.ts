// src/instrumentation.ts
import { WebTracerProvider } from '@opentelemetry/sdk-trace-web'
import { BatchSpanProcessor } from '@opentelemetry/sdk-trace-base'
import { OTLPTraceExporter } from '@opentelemetry/exporter-trace-otlp-http'
import { FetchInstrumentation } from '@opentelemetry/instrumentation-fetch'
import { DocumentLoadInstrumentation } from '@opentelemetry/instrumentation-document-load'
import { registerInstrumentations } from '@opentelemetry/instrumentation'
import { Resource } from '@opentelemetry/resources'
import { SEMRESATTRS_SERVICE_NAME } from '@opentelemetry/semantic-conventions'
import { ZoneContextManager } from '@opentelemetry/context-zone'
import { W3CTraceContextPropagator } from '@opentelemetry/core'
import { propagation, trace, context } from '@opentelemetry/api'

const provider = new WebTracerProvider({
  resource: new Resource({
    // Different service name from flashcore-store.
    // In Tempo/Grafana, traces from the analytics dashboard and the customer store
    // appear as separate services in the service map, making it easy to distinguish
    // "is this latency coming from the admin dashboard or the customer store?"
    [SEMRESATTRS_SERVICE_NAME]: 'flashcore-analytics',
    'deployment.environment': import.meta.env.MODE,
  }),
})

provider.addSpanProcessor(
  new BatchSpanProcessor(
    new OTLPTraceExporter({
      url: import.meta.env.VITE_OTEL_COLLECTOR_URL ?? '<http://localhost:4318/v1/traces>',
    })
  )
)

propagation.setGlobalPropagator(new W3CTraceContextPropagator())
provider.register({ contextManager: new ZoneContextManager() })

export const tracer = trace.getTracer('flashcore-analytics', '1.0.0')

export async function withSpan<T>(
  name: string,
  attributes: Record<string, string | number | boolean>,
  fn: () => Promise<T>
): Promise<T> {
  const span = tracer.startSpan(name, { attributes })
  return context.with(trace.setSpan(context.active(), span), async () => {
    try {
      const result = await fn()
      span.setStatus({ code: 1 })
      return result
    } catch (error) {
      span.setStatus({ code: 2, message: error instanceof Error ? error.message : 'Unknown' })
      span.recordException(error as Error)
      throw error
    } finally {
      span.end()
    }
  })
}