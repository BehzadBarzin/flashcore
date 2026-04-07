// src/components/LazyCharts.tsx
//
// Recharts is ~180KB gzipped. The KPI cards and sales ticker (~8KB) are
// immediately useful when the dashboard loads. The charts are secondary —
// operators glance at KPIs first, then look at trends.
//
// React.lazy + Suspense defers loading the Recharts bundle until the
// chart components are first rendered. The user sees KPI cards and the
// sales ticker immediately, and the charts "pop in" ~500ms later as
// the Recharts chunk downloads in the background.
//
// This is the correct application of code splitting:
// split by PERCEIVED importance, not by route. Both charts are on the same
// route (the main dashboard), but they're less critical on first render.

import { lazy, Suspense } from 'react'
import { LoadingSpinner } from './LoadingSpinner'
import type { GlobalStatMessage } from '@/hooks/useAnalyticsWebSocket'

// Dynamic imports: Vite sees these and emits separate chunk files.
// The chunk names (RevenueChart, TopProductsChart) appear in the
// Vite build output and can be preloaded via <link rel="modulepreload">
// if you want to be more aggressive about prefetching.
const RevenueChart = lazy(() => import('./RevenueChart').then(m => ({ default: m.RevenueChart })))
const TopProductsChart = lazy(() => import('./TopProductsChart').then(m => ({ default: m.TopProductsChart })))

interface Props {
  latestStats: GlobalStatMessage | null
}

export function LazyCharts({ latestStats }: Props) {
  return (
    <div className="grid grid-cols-1 lg:grid-cols-2 gap-4">
      {/* Each chart has its own Suspense boundary.
          If RevenueChart fails to load (network error), TopProductsChart
          still renders. A single boundary wrapping both would hide both
          charts if either chunk fails to download. */}
      <Suspense fallback={
        <div className="rounded-xl border border-gray-200 dark:border-gray-700 bg-white dark:bg-gray-800 p-6 shadow-sm">
          <LoadingSpinner />
        </div>
      }>
        <RevenueChart latestStats={latestStats} />
      </Suspense>

      <Suspense fallback={
        <div className="rounded-xl border border-gray-200 dark:border-gray-700 bg-white dark:bg-gray-800 p-6 shadow-sm">
          <LoadingSpinner />
        </div>
      }>
        <TopProductsChart stats={latestStats} />
      </Suspense>
    </div>
  )
}