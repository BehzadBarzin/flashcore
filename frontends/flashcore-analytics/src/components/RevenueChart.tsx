// src/components/RevenueChart.tsx
//
// This chart shows revenue-per-snapshot over the last 20 WebSocket pushes.
// Each push arrives every 5 seconds, so the chart window covers ~100 seconds.
//
// Why Recharts over D3?
// D3 is the most powerful charting library but requires imperative DOM
// manipulation that clashes with React's virtual DOM reconciliation.
// Recharts wraps D3 in a React component API — you declare what the chart
// should look like and Recharts handles the DOM mutations. The trade-off
// is less flexibility at the extreme edges of customization, which is
// acceptable for a standard line chart.
//
// Why not use a canvas-based library (Chart.js)?
// Canvas renders bitmaps — they don't participate in React's rendering model
// and can't be styled with CSS or inspected in DevTools. SVG-based Recharts
// charts ARE DOM elements: you can apply CSS transitions, select elements
// in tests, and read accessibility attributes. For an internal dashboard
// where debugging matters more than rendering 10,000 data points, SVG wins.

import { useEffect, useState } from 'react'
import {
  LineChart, Line, XAxis, YAxis, CartesianGrid,
  Tooltip, ResponsiveContainer, ReferenceLine,
} from 'recharts'
import type { GlobalStatMessage } from '@/hooks/useAnalyticsWebSocket'

interface DataPoint {
  time: string
  revenue: number
  orders: number
}

// Maximum number of data points to keep in the rolling window.
// 20 points × 5s per push = 100 second window.
// Keeping more than ~50 points causes the SVG to grow in element count,
// which can cause 60fps chart animations to drop frames on low-end hardware.
const MAX_POINTS = 20

interface Props {
  latestStats: GlobalStatMessage | null
}

export function RevenueChart({ latestStats }: Props) {
  const [data, setData] = useState<DataPoint[]>([])

  // Append new data point when a WebSocket stats message arrives.
  // Using functional setState ensures we always operate on the latest
  // state even if multiple messages arrive within the same React batch.
  useEffect(() => {
    if (!latestStats) return

    setData((prev) => {
      const newPoint: DataPoint = {
        // Format as HH:MM:SS for the X-axis label.
        time: new Date(latestStats.snapshotAt).toLocaleTimeString(),
        revenue: Math.round(latestStats.totalRevenue * 100) / 100,
        orders: latestStats.totalOrders,
      }

      // Sliding window: drop the oldest point when we exceed MAX_POINTS.
      // Array.slice(-MAX_POINTS + 1) returns all but the first element when
      // the array is already at capacity, then we append the new point.
      const updated = [...prev.slice(-(MAX_POINTS - 1)), newPoint]
      return updated
    })
  }, [latestStats])

  if (data.length === 0) {
    return (
      <div className="flex items-center justify-center h-64 text-gray-400">
        <p>Waiting for live data…</p>
      </div>
    )
  }

  // Calculate average revenue for the ReferenceLine (target line).
  const avgRevenue =
    data.reduce((sum, d) => sum + d.revenue, 0) / data.length

  return (
    <div className="rounded-xl border border-gray-200 dark:border-gray-700 bg-white dark:bg-gray-800 p-6 shadow-sm">
      <h2 className="text-base font-semibold mb-4">
        Revenue Per Snapshot (last {data.length * 5}s)
      </h2>
      {/* ResponsiveContainer: fills its parent's width automatically.
          Without it, the chart would have a fixed pixel width that breaks
          on mobile or when the browser window is resized. */}
      <ResponsiveContainer width="100%" height={300}>
        <LineChart data={data} margin={{ top: 5, right: 20, left: 10, bottom: 5 }}>
          <CartesianGrid strokeDasharray="3 3" stroke="#374151" opacity={0.3} />
          <XAxis
            dataKey="time"
            tick={{ fontSize: 11, fill: '#9ca3af' }}
            // Show only every 4th label to avoid overlapping on narrow screens.
            interval={3}
          />
          <YAxis
            tick={{ fontSize: 11, fill: '#9ca3af' }}
            tickFormatter={(v: number) => `$${v.toLocaleString()}`}
            width={70}
          />
          <Tooltip
            formatter={(value: number) => [`$${value.toFixed(2)}`, 'Revenue']}
            contentStyle={{
              backgroundColor: '#1f2937',
              border: '1px solid #374151',
              borderRadius: '8px',
              color: '#f9fafb',
            }}
          />
          {/* ReferenceLine shows the rolling average — operators can
              see at a glance whether the current snapshot is above or
              below trend without needing to calculate it mentally. */}
          <ReferenceLine
            y={avgRevenue}
            stroke="#f97316"
            strokeDasharray="4 4"
            label={{
              value: 'avg',
              position: 'right',
              fill: '#f97316',
              fontSize: 11,
            }}
          />
          <Line
            type="monotone"
            dataKey="revenue"
            stroke="#3b82f6"
            strokeWidth={2}
            dot={false}
            // isAnimationActive: animated line drawing on data update.
            // Set to false if you find it janky at high update frequency.
            isAnimationActive={true}
            animationDuration={300}
          />
        </LineChart>
      </ResponsiveContainer>
    </div>
  )
}