// src/components/TopProductsChart.tsx
import {
  BarChart, Bar, XAxis, YAxis, CartesianGrid,
  Tooltip, ResponsiveContainer, Cell,
} from 'recharts'
import type { GlobalStatMessage } from '@/hooks/useAnalyticsWebSocket'

// Colors cycle through this palette for up to 10 products.
// Using distinct hues rather than shades of one color makes it easier
// to identify products at a glance without reading the axis labels.
const BAR_COLORS = [
  '#3b82f6', '#10b981', '#f97316', '#8b5cf6',
  '#ec4899', '#14b8a6', '#f59e0b', '#ef4444',
  '#6366f1', '#84cc16',
]

interface Props {
  stats: GlobalStatMessage | null
}

export function TopProductsChart({ stats }: Props) {
  const products = stats?.topProducts ?? []

  if (products.length === 0) {
    return (
      <div className="flex items-center justify-center h-64 text-gray-400">
        <p>No product data yet…</p>
      </div>
    )
  }

  const chartData = products.map((p) => ({
    // Truncate long product names to 12 characters to prevent X-axis overflow.
    // The full name appears in the Tooltip on hover.
    name: p.productName.length > 12
      ? p.productName.slice(0, 12) + '…'
      : p.productName,
    fullName: p.productName,
    revenue: Math.round(p.revenue * 100) / 100,
    units: p.unitsSold,
  }))

  return (
    <div className="rounded-xl border border-gray-200 dark:border-gray-700 bg-white dark:bg-gray-800 p-6 shadow-sm">
      <h2 className="text-base font-semibold mb-4">Top Products by Revenue</h2>
      <ResponsiveContainer width="100%" height={300}>
        <BarChart data={chartData} margin={{ top: 5, right: 20, left: 10, bottom: 40 }}>
          <CartesianGrid strokeDasharray="3 3" stroke="#374151" opacity={0.3} />
          <XAxis
            dataKey="name"
            tick={{ fontSize: 11, fill: '#9ca3af' }}
            // angle: rotate X-axis labels 45° to prevent overlap on narrow charts.
            angle={-30}
            textAnchor="end"
            interval={0}
          />
          <YAxis
            tick={{ fontSize: 11, fill: '#9ca3af' }}
            tickFormatter={(v: number) => `$${v.toLocaleString()}`}
            width={70}
          />
          <Tooltip
            formatter={(value: number, _name: string, props: { payload?: { fullName: string; units: number } }) => [
              `$${value.toFixed(2)} (${props.payload?.units ?? 0} units)`,
              props.payload?.fullName ?? '',
            ]}
            contentStyle={{
              backgroundColor: '#1f2937',
              border: '1px solid #374151',
              borderRadius: '8px',
              color: '#f9fafb',
            }}
          />
          <Bar dataKey="revenue" radius={[4, 4, 0, 0]}>
            {chartData.map((_, index) => (
              <Cell
                key={`cell-${index}`}
                fill={BAR_COLORS[index % BAR_COLORS.length]}
              />
            ))}
          </Bar>
        </BarChart>
      </ResponsiveContainer>
    </div>
  )
}