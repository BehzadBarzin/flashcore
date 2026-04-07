// src/hooks/useAnalyticsWebSocket.ts
//
// Why a custom hook instead of putting STOMP logic in the component?
// Two reasons:
//   1. Multiple components (SalesTicker, KpiCards, RevenueChart) subscribe
//      to the same WebSocket topics. Without a hook, each component would
//      open its own STOMP connection — wasteful and potentially rate-limited.
//   2. Testability: the hook can be mocked in component tests, replacing
//      the real STOMP client with a function that dispatches fake messages.
//
// In production, this would use a shared STOMP client context (React Context
// + useContext) so all components share one TCP connection. For this tutorial,
// the hook creates one connection per consumer for clarity.

import { useEffect, useState, useRef } from 'react'
import { Client as StompClient } from '@stomp/stompjs'
import SockJS from 'sockjs-client'
import { logger } from '@/logger'

export interface SaleEventMessage {
  eventType: string
  productId: string
  productName: string
  quantity: number
  totalPrice: number
  occurredAt: string
}

export interface GlobalStatMessage {
  totalOrders: number
  totalRevenue: number
  snapshotAt: string
  topProducts: Array<{
    productId: string
    productName: string
    unitsSold: number
    revenue: number
  }>
}

interface UseAnalyticsWebSocketResult {
  latestSaleEvent: SaleEventMessage | null
  globalStats: GlobalStatMessage | null
  isConnected: boolean
}

export function useAnalyticsWebSocket(): UseAnalyticsWebSocketResult {
  const [latestSaleEvent, setLatestSaleEvent] = useState<SaleEventMessage | null>(null)
  const [globalStats, setGlobalStats] = useState<GlobalStatMessage | null>(null)
  const [isConnected, setIsConnected] = useState(false)
  const clientRef = useRef<StompClient | null>(null)

  useEffect(() => {
    const client = new StompClient({
      webSocketFactory: () => new SockJS('/analytics-ws'),
      reconnectDelay: 5000,
      heartbeatIncoming: 4000,
      heartbeatOutgoing: 4000,

      onConnect: () => {
        setIsConnected(true)
        logger.info('Analytics WebSocket connected')

        // Subscribe to raw sale events (one message per order).
        // Used by the SalesTicker component to show a scrolling feed.
        client.subscribe('/topic/analytics/sales', (message) => {
          try {
            const event = JSON.parse(message.body) as SaleEventMessage
            setLatestSaleEvent(event)
          } catch (err) {
            logger.error('Failed to parse sale event message', { error: String(err) })
          }
        })

        // Subscribe to aggregated global stats (pushed every 5 seconds).
        // Used by KpiCards and RevenueChart.
        client.subscribe('/topic/analytics/stats', (message) => {
          try {
            const stats = JSON.parse(message.body) as GlobalStatMessage
            setGlobalStats(stats)
          } catch (err) {
            logger.error('Failed to parse global stats message', { error: String(err) })
          }
        })
      },

      onDisconnect: () => {
        setIsConnected(false)
        logger.warn('Analytics WebSocket disconnected')
      },

      onStompError: (frame) => {
        logger.error('STOMP error on analytics WebSocket', { body: frame.body })
      },
    })

    client.activate()
    clientRef.current = client

    return () => {
      client.deactivate()
      clientRef.current = null
    }
  }, []) // Empty deps: connect once on mount, disconnect on unmount

  return { latestSaleEvent, globalStats, isConnected }
}