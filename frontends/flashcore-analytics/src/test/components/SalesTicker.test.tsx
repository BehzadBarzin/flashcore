// src/test/components/SalesTicker.test.tsx
import { describe, it, expect } from 'vitest'
import { render, screen, act } from '@testing-library/react'
import { SalesTicker } from '@/components/SalesTicker'
import type { SaleEventMessage } from '@/hooks/useAnalyticsWebSocket'

function makeSaleEvent(productName: string, price: number): SaleEventMessage {
  return {
    eventType: 'SALE_COMPLETED',
    productId: `p-${productName}`,
    productName,
    quantity: 1,
    totalPrice: price,
    occurredAt: new Date().toISOString(),
  }
}

describe('SalesTicker', () => {
  it('shows waiting message when no events received', () => {
    render(<SalesTicker latestEvent={null} />)
    expect(screen.getByText(/waiting for sales/i)).toBeInTheDocument()
  })

  it('shows sale event when latestEvent is provided', () => {
    const event = makeSaleEvent('Flash Widget', 19.99)
    render(<SalesTicker latestEvent={event} />)
    expect(screen.getByText('Flash Widget')).toBeInTheDocument()
    expect(screen.getByText('$19.99')).toBeInTheDocument()
  })

  it('accumulates multiple events as prop changes', () => {
    const { rerender } = render(
      <SalesTicker latestEvent={makeSaleEvent('Widget A', 10.00)} />
    )
    expect(screen.getByText('Widget A')).toBeInTheDocument()

    rerender(<SalesTicker latestEvent={makeSaleEvent('Widget B', 20.00)} />)

    // Both entries should be visible — the ticker accumulates
    expect(screen.getByText('Widget A')).toBeInTheDocument()
    expect(screen.getByText('Widget B')).toBeInTheDocument()
  })
})