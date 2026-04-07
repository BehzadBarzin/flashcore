// src/components/OrdersTable.tsx
//
// React 19 + TanStack Query useInfiniteQuery:
// The orders table shows a paginated list of all orders across all users.
// Rather than loading all 100,000+ orders at once (crashing the browser)
// or requiring manual page number navigation, useInfiniteQuery implements
// "load more" pagination:
//
//   - Initial load: fetch page 0 (20 orders)
//   - User scrolls to bottom: fetch page 1 (next 20 orders)
//   - Data accumulates: all loaded pages are in the cache simultaneously
//
// Why "load more" over traditional pagination for this use case?
// Operators watching a flash sale don't navigate to "page 5" — they scroll
// down looking for anomalies. "Load more" matches their mental model better.
// Traditional pagination requires knowing WHICH page to navigate to, which
// is only useful when you know the exact row number you're looking for.

import { useInfiniteQuery } from '@tanstack/react-query'
import { useRef, useCallback, useEffect } from 'react'
import { apiClient } from '@/api/client'
import { LoadingSpinner } from '@/components/LoadingSpinner'

const STATUS_COLORS: Record<string, string> = {
  COMPLETED: 'text-green-600 dark:text-green-400',
  PENDING:   'text-yellow-600 dark:text-yellow-400',
  CANCELLED: 'text-red-600 dark:text-red-400',
  EXPIRED:   'text-gray-400',
}

export function OrdersTable() {
  const {
    data,
    fetchNextPage,
    hasNextPage,
    isFetchingNextPage,
    isLoading,
    error,
  } = useInfiniteQuery({
    queryKey: ['admin-orders'],
    queryFn: async ({ pageParam = 0 }) => {
      const { data, error } = await apiClient.GET('/api/v1/admin/orders', {
        params: { query: { page: pageParam as number, size: 20 } },
      })
      if (error) throw error
      return data
    },
    // getNextPageParam: tells React Query what pageParam to pass for the next page.
    // Spring's Page<T> returns `last: boolean` — if last is true, return undefined
    // (no more pages), otherwise return the next page number.
    // React Query sets hasNextPage=false when getNextPageParam returns undefined.
    getNextPageParam: (lastPage) =>
      lastPage?.last ? undefined : (lastPage?.number ?? 0) + 1,
    initialPageParam: 0,
  })

  // Intersection Observer for infinite scroll.
  // When the sentinel div (the empty div at the bottom of the list) enters
  // the viewport, fetchNextPage() is called automatically.
  // This is far better UX than a "Load More" button — the user never has to
  // click; they just scroll. The sentinel approach is also more efficient than
  // attaching a scroll event listener, which fires hundreds of times per second.
  const sentinelRef = useRef<HTMLDivElement | null>(null)

  const handleObserver = useCallback(
    (entries: IntersectionObserverEntry[]) => {
      const [entry] = entries
      if (entry?.isIntersecting && hasNextPage && !isFetchingNextPage) {
        void fetchNextPage()
      }
    },
    [fetchNextPage, hasNextPage, isFetchingNextPage]
  )

  useEffect(() => {
    const sentinel = sentinelRef.current
    if (!sentinel) return

    const observer = new IntersectionObserver(handleObserver, {
      // rootMargin: '200px' means the observer fires 200px BEFORE the sentinel
      // enters the viewport. This pre-fetches the next page while the user is
      // still scrolling, so the new rows appear before they reach the bottom.
      rootMargin: '200px',
    })

    observer.observe(sentinel)
    return () => observer.unobserve(sentinel)
  }, [handleObserver])

  if (isLoading) return <LoadingSpinner />
  if (error) {
    return (
      <p className="text-center py-8 text-red-600">Failed to load orders.</p>
    )
  }

  // useInfiniteQuery stores pages as data.pages: Page<Order>[]
  // flatMap extracts the content arrays and merges them into one flat list.
  const orders = data?.pages.flatMap((page) => page?.content ?? []) ?? []

  return (
    <div className="rounded-xl border border-gray-200 dark:border-gray-700 bg-white dark:bg-gray-800 shadow-sm overflow-hidden">
      <div className="px-6 py-4 border-b border-gray-200 dark:border-gray-700">
        <h2 className="text-base font-semibold">All Orders</h2>
      </div>
      <div className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-gray-50 dark:bg-gray-700/50">
            <tr>
              {['Order ID', 'Product', 'User', 'Qty', 'Total', 'Status', 'Time'].map(
                (h) => (
                  <th
                    key={h}
                    className="px-4 py-3 text-left text-xs font-semibold text-gray-500 dark:text-gray-400 uppercase tracking-wider"
                  >
                    {h}
                  </th>
                )
              )}
            </tr>
          </thead>
          <tbody className="divide-y divide-gray-100 dark:divide-gray-700">
            {orders.map((order) => (
              <tr
                key={order.id}
                className="hover:bg-gray-50 dark:hover:bg-gray-700/30 transition-colors"
              >
                <td className="px-4 py-3 font-mono text-xs text-gray-400">
                  {order.id?.slice(0, 8)}…
                </td>
                <td className="px-4 py-3 font-medium max-w-xs truncate">
                  {order.productName}
                </td>
                <td className="px-4 py-3 text-gray-500 font-mono text-xs">
                  {order.userId?.slice(0, 8)}…
                </td>
                <td className="px-4 py-3 tabular-nums">{order.quantity}</td>
                <td className="px-4 py-3 font-bold tabular-nums">
                  ${order.totalPrice?.toFixed(2)}
                </td>
                <td className="px-4 py-3">
                  <span className={`font-medium ${STATUS_COLORS[order.status ?? ''] ?? 'text-gray-400'}`}>
                    {order.status}
                  </span>
                </td>
                <td className="px-4 py-3 text-gray-400 text-xs">
                  {order.createdAt
                    ? new Date(order.createdAt).toLocaleTimeString()
                    : '—'}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      {/* Sentinel div — IntersectionObserver watches this element */}
      <div ref={sentinelRef} className="h-4" />

      {isFetchingNextPage && (
        <div className="py-4">
          <LoadingSpinner />
        </div>
      )}

      {!hasNextPage && orders.length > 0 && (
        <p className="text-center py-4 text-sm text-gray-400">
          All {orders.length} orders loaded
        </p>
      )}
    </div>
  )
}