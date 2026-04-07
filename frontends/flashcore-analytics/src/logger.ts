// src/logger.ts
// Identical pattern to flashcore-store logger but with service name 'flashcore-analytics'.
// See Chapter 10.6 for full explanation of the buffering, Loki push format,
// and why structured logging from the browser matters for incident response.
import { trace } from '@opentelemetry/api'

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

const LOKI_URL = import.meta.env.VITE_LOKI_URL ?? '<http://localhost:3100>'
const logBuffer: LogEntry[] = []
let flushTimer: ReturnType<typeof setTimeout> | null = null

function getActiveSpanContext() {
  const activeSpan = trace.getActiveSpan()
  if (!activeSpan) return { traceId: 'none', spanId: 'none' }
  const ctx = activeSpan.spanContext()
  return { traceId: ctx.traceId, spanId: ctx.spanId }
}

async function flushLogs() {
  if (logBuffer.length === 0) return
  const toFlush = [...logBuffer]
  logBuffer.length = 0

  const streams = ['DEBUG', 'INFO', 'WARN', 'ERROR'].map(level => ({
    stream: { service: 'flashcore-analytics', env: import.meta.env.MODE, level },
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
      keepalive: true,
    })
  } catch { /* swallow — logging must never break the app */ }
}

function scheduleFlush() {
  if (flushTimer) return
  flushTimer = setTimeout(() => { flushTimer = null; void flushLogs() }, 2000)
}

function log(level: LogLevel, message: string, meta: Record<string, unknown> = {}) {
  const { traceId, spanId } = getActiveSpanContext()
  const entry: LogEntry = {
    timestamp: new Date().toISOString(),
    level, message, traceId, spanId,
    service: 'flashcore-analytics',
    page: window.location.pathname,
    ...meta,
  }
  if (import.meta.env.DEV) {
    const fn = level === 'ERROR' ? console.error : level === 'WARN' ? console.warn : console.log
    fn(`[${level}] ${message}`, meta)
  }
  logBuffer.push(entry)
  scheduleFlush()
}

window.addEventListener('beforeunload', () => void flushLogs())

export const logger = {
  debug: (m: string, meta?: Record<string, unknown>) => log('DEBUG', m, meta),
  info:  (m: string, meta?: Record<string, unknown>) => log('INFO',  m, meta),
  warn:  (m: string, meta?: Record<string, unknown>) => log('WARN',  m, meta),
  error: (m: string, meta?: Record<string, unknown>) => log('ERROR', m, meta),
}