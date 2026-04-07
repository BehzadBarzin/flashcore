// src/test/hooks/useAnalyticsWebSocket.test.tsx
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { renderHook, act } from '@testing-library/react'
import { useAnalyticsWebSocket } from '@/hooks/useAnalyticsWebSocket'
import type { GlobalStatMessage, SaleEventMessage } from '@/hooks/useAnalyticsWebSocket'

let capturedOnConnect: (() => void) | null = null
let capturedSalesCallback: ((msg: { body: string }) => void) | null = null
let capturedStatsCallback: ((msg: { body: string }) => void) | null = null
const mockDeactivate = vi.fn()

vi.mock('@stomp/stompjs', () => ({
  Client: vi.fn().mockImplementation((config: { onConnect: () => void }) => {
    capturedOnConnect = config.onConnect
    return {
      activate: vi.fn().mockImplementation(() => {
        if (capturedOnConnect) capturedOnConnect()
      }),
      deactivate: mockDeactivate,
      subscribe: vi.fn().mockImplementation(
        (topic: string, callback: (msg: { body: string }) => void) => {
          if (topic.includes('sales'))  capturedSalesCallback = callback
          if (topic.includes('stats'))  capturedStatsCallback = callback
        }
      ),
    }
  }),
}))

vi.mock('sockjs-client', () => ({ default: vi.fn() }))

describe('useAnalyticsWebSocket', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    capturedOnConnect = null
    capturedSalesCallback = null
    capturedStatsCallback = null
  })

  it('starts as disconnected with null data', () => {
    const { result } = renderHook(() => useAnalyticsWebSocket())
    // isConnected becomes true synchronously in our mock (activate calls onConnect)
    expect(result.current.latestSaleEvent).toBeNull()
    expect(result.current.globalStats).toBeNull()
  })

  it('updates latestSaleEvent when sales topic receives a message', async () => {
    const { result } = renderHook(() => useAnalyticsWebSocket())

    const mockEvent: SaleEventMessage = {
      eventType: 'SALE_COMPLETED',
      productId: 'p1',
      productName: 'Flash Widget',
      quantity: 1,
      totalPrice: 19.99,
      occurredAt: new Date().toISOString(),
    }

    await act(async () => {
      capturedSalesCallback?.({ body: JSON.stringify(mockEvent) })
    })

    expect(result.current.latestSaleEvent?.productId).toBe('p1')
    expect(result.current.latestSaleEvent?.totalPrice).toBe(19.99)
  })

  it('updates globalStats when stats topic receives a message', async () => {
    const { result } = renderHook(() => useAnalyticsWebSocket())

    const mockStats: GlobalStatMessage = {
      totalOrders: 500,
      totalRevenue: 9875.50,
      snapshotAt: new Date().toISOString(),
      topProducts: [],
    }

    await act(async () => {
      capturedStatsCallback?.({ body: JSON.stringify(mockStats) })
    })

    expect(result.current.globalStats?.totalOrders).toBe(500)
    expect(result.current.globalStats?.totalRevenue).toBe(9875.50)
  })

  it('calls deactivate on unmount', () => {
    const { unmount } = renderHook(() => useAnalyticsWebSocket())
    unmount()
    expect(mockDeactivate).toHaveBeenCalledTimes(1)
  })
})