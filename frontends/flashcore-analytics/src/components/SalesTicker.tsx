// src/components/SalesTicker.tsx
//
// The ticker shows a scrolling feed of individual sale events.
// Each sale event from /topic/analytics/sales creates one row.
//
// Why keep a fixed-length array (capped at 50 entries)?
// React reconciles the DOM on every state update. If you append indefinitely,
// after 10 minutes of a flash sale (600 events/minute × 10 min = 6,000 rows),
// React's reconciliation of a 6,000-row list takes 50-100ms per update —
// enough to block the main thread and freeze the charts.
// Capping at 50 rows means every update reconciles a fixed-size list: O(1) cost.

import { useEffect, useState } from 'react'
import { ShoppingBag } from 'lucide-react'
import type { SaleEventMessage } from '@/hooks/useAnalyticsWebSocket'

const MAX_TICKER_ITEMS = 50

interface TickerEntry extends SaleEventMessage {
  id: string // synthetic ID for React key
}

interface Props {
  latestEvent: SaleEventMessage | null
}

export function SalesTicker({ latestEvent }: Props) {
  const [entries, setEntries] = useState<TickerEntry[]>([])

  useEffect(() => {
    if (!latestEvent) return

    setEntries((prev) => {
      const newEntry: TickerEntry = {
        ...latestEvent,
        // crypto.randomUUID() as the React key.
        // Using the event's occurredAt timestamp as key would fail for rapid
        // events in the same millisecond (same key = React skips the add).
        id: crypto.randomUUID(),
      }
      // Prepend new entries so newest appears at the top.
      // slice(0, MAX_TICKER_ITEMS) trims the tail (oldest entries).
      return [newEntry, ...prev].slice(0, MAX_TICKER_ITEMS)
    })
  }, [latestEvent])

  if (entries.length === 0) {
    return (
      <div className="flex items-center justify-center h-32 text-gray-400">
        <p className="text-sm">Waiting for sales…</p>
      </div>
    )
  }

  return (
    <div className="rounded-xl border border-gray-200 dark:border-gray-700 bg-white dark:bg-gray-800 p-4 shadow-sm">
      <h2 className="text-base font-semibold mb-3 flex items-center gap-2">
        <ShoppingBag className="h-4 w-4 text-orange-500" />
        Live Sales Feed
      </h2>
      {/* overflow-y-auto + max-h: creates a scrollable ticker box.
          The newest entry is always at the top; the user can scroll down
          to see older entries without the UI jumping. */}
      <div className="space-y-2 max-h-80 overflow-y-auto">
        {entries.map((entry, index) => (
          <div
            key={entry.id}
            // Fade in the newest entry only (index 0).
            // Existing entries don't re-animate; only the new arrival does.
            className={`flex items-center justify-between rounded-lg px-3 py-2 text-sm
              ${index === 0
                ? 'bg-orange-50 dark:bg-orange-900/20 animate-pulse-once'
                : 'bg-gray-50 dark:bg-gray-700/50'
              }`}
          >
            <div className="min-w-0 flex-1">
              <span className="font-medium truncate block">{entry.productName}</span>
              <span className="text-xs text-gray-400">
                {new Date(entry.occurredAt).toLocaleTimeString()} · qty {entry.quantity}
              </span>
            </div>
            <span className="ml-4 font-bold text-green-600 dark:text-green-400 tabular-nums">
              ${entry.totalPrice.toFixed(2)}
            </span>
          </div>
        ))}
      </div>
    </div>
  )
}