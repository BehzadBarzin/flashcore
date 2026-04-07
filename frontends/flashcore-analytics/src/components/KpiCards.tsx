// src/components/KpiCards.tsx
//
// KPI cards show total orders, total revenue, and connection status.
// They update every time a new globalStats message arrives via WebSocket.
// The animation on value change uses CSS transitions rather than a JS
// animation library — lighter bundle, sufficient for number changes.

import { TrendingUp, ShoppingBag, Wifi, WifiOff } from 'lucide-react'
import type { GlobalStatMessage } from '@/hooks/useAnalyticsWebSocket'

interface Props {
  stats: GlobalStatMessage | null
  isConnected: boolean
}

function KpiCard({
  title,
  value,
  icon: Icon,
  color,
}: {
  title: string
  value: string
  icon: React.ElementType
  color: string
}) {
  return (
    <div className="rounded-xl border border-gray-200 dark:border-gray-700 bg-white dark:bg-gray-800 p-6 shadow-sm">
      <div className="flex items-center justify-between mb-2">
        <p className="text-sm font-medium text-gray-500 dark:text-gray-400">{title}</p>
        <div className={`rounded-full p-2 ${color}`}>
          <Icon className="h-4 w-4" />
        </div>
      </div>
      {/* tabular-nums prevents the number from shifting width as it updates.
          Without this, digits jumping from 1→2 characters cause layout reflow
          that makes the card visually "jitter" during a high-sale moment. */}
      <p className="text-3xl font-bold tabular-nums transition-all duration-300">
        {value}
      </p>
    </div>
  )
}

export function KpiCards({ stats, isConnected }: Props) {
  return (
    <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 gap-4">
      <KpiCard
        title="Total Orders (window)"
        value={stats ? stats.totalOrders.toLocaleString() : '—'}
        icon={ShoppingBag}
        color="bg-blue-100 dark:bg-blue-900/30 text-blue-600 dark:text-blue-400"
      />
      <KpiCard
        title="Total Revenue (window)"
        value={stats ? `$${stats.totalRevenue.toLocaleString(undefined, {
          minimumFractionDigits: 2,
          maximumFractionDigits: 2,
        })}` : '—'}
        icon={TrendingUp}
        color="bg-green-100 dark:bg-green-900/30 text-green-600 dark:text-green-400"
      />
      <div className="rounded-xl border border-gray-200 dark:border-gray-700 bg-white dark:bg-gray-800 p-6 shadow-sm">
        <div className="flex items-center justify-between mb-2">
          <p className="text-sm font-medium text-gray-500 dark:text-gray-400">
            Live Feed
          </p>
          <div className={`rounded-full p-2 ${isConnected
            ? 'bg-green-100 dark:bg-green-900/30 text-green-600'
            : 'bg-red-100 dark:bg-red-900/30 text-red-600'
          }`}>
            {isConnected ? <Wifi className="h-4 w-4" /> : <WifiOff className="h-4 w-4" />}
          </div>
        </div>
        <p className={`text-xl font-semibold ${
          isConnected
            ? 'text-green-600 dark:text-green-400'
            : 'text-red-500 dark:text-red-400'
        }`}>
          {isConnected ? 'Connected' : 'Reconnecting…'}
        </p>
        {stats && (
          <p className="text-xs text-gray-400 mt-1">
            Last update: {new Date(stats.snapshotAt).toLocaleTimeString()}
          </p>
        )}
      </div>
    </div>
  )
}