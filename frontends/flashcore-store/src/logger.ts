// src/logger.ts
//
// Why ship logs from the browser to Loki?
//
// console.log() is ephemeral — it exists only in the user's DevTools until
// the tab closes. When a user reports "the flash sale page crashed," you have
// no record of what happened in their browser. By shipping structured JSON logs
// to Loki, you can query: "show all ERROR logs from userId=456 on the FlashSalePage
// in the last hour," correlating with the traceId to find the backend span.
//
// This is structured observability for the frontend, matching the pattern
// already implemented in every backend service via logback-spring.xml + Loki4j.

import { trace, context } from '@opentelemetry/api'

type LogLevel = 'DEBUG' | 'INFO' | 'WARN' | 'ERROR'

interface LogEntry {
  timestamp: string
  level: LogLevel
  message: string
  traceId: string
  spanId: string
  service: string
  page: string
  userId?: string
  [key: string]: unknown
}

// getLokiEndpoint returns the Loki push API URL.
// In local development this goes directly to Loki.
// In production this should go through an authenticated gateway that
// strips client-controlled headers and attaches the correct tenant label.
// Never allow browsers to push directly to Loki in production without
// authentication — anyone could flood your log storage.
const LOKI_URL = import.meta.env.VITE_LOKI_URL ?? '<http://localhost:3100>'

// Buffer log entries and flush in batches to reduce HTTP request overhead.
// Loki's /loki/api/v1/push accepts a batch of log streams in one request.
const logBuffer: LogEntry[] = []
let flushTimer: ReturnType<typeof setTimeout> | null = null

function getActiveSpanContext() {
  // Read the active span from the OTel context.
  // If instrumentation.ts was imported first, there is always an active
  // context (though not always an active span).
  const activeSpan = trace.getActiveSpan()
  if (!activeSpan) return { traceId: 'none', spanId: 'none' }
  const ctx = activeSpan.spanContext()
  return { traceId: ctx.traceId, spanId: ctx.spanId }
}

async function flushLogs() {
  if (logBuffer.length === 0) return

  const toFlush = [...logBuffer]
  logBuffer.length = 0

  // Loki push API format:
  // { streams: [{ stream: { labels }, values: [[timestampNs, logLine], ...] }] }
  // timestamp must be in nanoseconds (Unix epoch * 1_000_000).
  // The stream labels are low-cardinality: service, env, level.
  // Individual field values (userId, traceId) go in the log line JSON,
  // NOT in labels — high-cardinality labels create index explosion in Loki.
  const streams = ['DEBUG', 'INFO', 'WARN', 'ERROR'].map(level => ({
    stream: {
      service: 'flashcore-store',
      env: import.meta.env.MODE,
      level,
    },
    values: toFlush
      .filter(e => e.level === level)
      .map(entry => [
        (Date.parse(entry.timestamp) * 1_000_000).toString(),
        JSON.stringify(entry),
      ]),
  })).filter(s => s.values.length > 0)

  if (streams.length === 0) return

  try {
    await fetch(`${LOKI_URL}/loki/api/v1/push`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ streams }),
      // keepalive: true ensures this request completes even if the page is
      // closing (beforeunload). Without it, in-flight fetch requests are
      // cancelled when the page navigates away, losing your "page exit" logs.
      keepalive: true,
    })
  } catch {
    // Swallow errors silently — a logging failure must never break the application.
    // The developer can see these in the console if needed.
  }
}

function scheduleFlush() {
  if (flushTimer) return
  flushTimer = setTimeout(() => {
    flushTimer = null
    void flushLogs()
  }, 2000) // Flush every 2 seconds
}

function log(
  level: LogLevel,
  message: string,
  meta: Record<string, unknown> = {}
) {
  const { traceId, spanId } = getActiveSpanContext()

  const entry: LogEntry = {
    timestamp: new Date().toISOString(),
    level,
    message,
    traceId,
    spanId,
    service: 'flashcore-store',
    page: window.location.pathname,
    ...meta,
  }

  // Always print to console in development for immediate visibility.
  if (import.meta.env.DEV) {
    const consoleFn =
      level === 'ERROR' ? console.error :
      level === 'WARN'  ? console.warn  :
      level === 'DEBUG' ? console.debug : console.log
    consoleFn(`[${level}] ${message}`, meta)
  }

  logBuffer.push(entry)
  scheduleFlush()
}

// Flush any remaining logs when the user navigates away.
// This is the browser equivalent of Logback's shutdown hook.
window.addEventListener('beforeunload', () => void flushLogs())

export const logger = {
  debug: (message: string, meta?: Record<string, unknown>) =>
    log('DEBUG', message, meta),
  info:  (message: string, meta?: Record<string, unknown>) =>
    log('INFO',  message, meta),
  warn:  (message: string, meta?: Record<string, unknown>) =>
    log('WARN',  message, meta),
  error: (message: string, meta?: Record<string, unknown>) =>
    log('ERROR', message, meta),
}