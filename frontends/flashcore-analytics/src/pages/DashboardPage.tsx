// src/pages/DashboardPage.tsx
//
// The dashboard composes all components into a single view.
// Data flows downward from the useAnalyticsWebSocket hook into each component.
// No component fetches its own WebSocket data — they are pure presentational
// components that receive props. This makes each component independently
// testable without a real WebSocket.

import { useAnalyticsWebSocket } from '@/hooks/useAnalyticsWebSocket'
import { KpiCards } from '@/components/KpiCards'
import { SalesTicker } from '@/components/SalesTicker'
import { LazyCharts } from '@/components/LazyCharts'
import { OrdersTable } from '@/components/OrdersTable'
import { logger } from '@/logger'
import { useEffect } from 'react'

export default function DashboardPage() {
  const { latestSaleEvent, globalStats, isConnected } = useAnalyticsWebSocket()

  useEffect(() => {
    logger.info('Analytics dashboard mounted')
    return () => logger.info('Analytics dashboard unmounted')
  }, [])

  return (
    <div className="space-y-6">
      <div className="flex items-center justify-between">
        <h1 className="text-2xl font-bold">FlashCore Analytics</h1>
        <span className="text-sm text-gray-500">
          Live data — updates every 5 seconds
        </span>
      </div>

      {/* KPI summary row */}
      <KpiCards stats={globalStats} isConnected={isConnected} />

      {/* Charts + Ticker side by side on large screens */}
      <div className="grid grid-cols-1 xl:grid-cols-3 gap-6">
        <div className="xl:col-span-2 space-y-4">
          {/* LazyCharts loads Recharts only when first rendered */}
          <LazyCharts latestStats={globalStats} />
        </div>
        <div>
          <SalesTicker latestEvent={latestSaleEvent} />
        </div>
      </div>

      {/* Full orders table with infinite scroll */}
      <OrdersTable />
    </div>
  )
}