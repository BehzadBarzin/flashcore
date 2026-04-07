// src/test/components/KpiCards.test.tsx
import { describe, it, expect } from 'vitest'
import { render, screen } from '@testing-library/react'
import { KpiCards } from '@/components/KpiCards'
import type { GlobalStatMessage } from '@/hooks/useAnalyticsWebSocket'

describe('KpiCards', () => {
  it('shows dashes when stats are null', () => {
    render(<KpiCards stats={null} isConnected={false} />)
    // Both metric cards should show "—" as placeholder
    expect(screen.getAllByText('—')).toHaveLength(2)
    expect(screen.getByText('Reconnecting…')).toBeInTheDocument()
  })

  it('renders formatted revenue and order count from stats', () => {
    const mockStats: GlobalStatMessage = {
      totalOrders: 1500,
      totalRevenue: 29850.75,
      snapshotAt: new Date().toISOString(),
      topProducts: [],
    }

    render(<KpiCards stats={mockStats} isConnected={true} />)

    expect(screen.getByText('1,500')).toBeInTheDocument()
    expect(screen.getByText('$29,850.75')).toBeInTheDocument()
    expect(screen.getByText('Connected')).toBeInTheDocument()
  })

  it('shows Reconnecting state when disconnected', () => {
    const mockStats: GlobalStatMessage = {
      totalOrders: 100,
      totalRevenue: 999.99,
      snapshotAt: new Date().toISOString(),
      topProducts: [],
    }
    render(<KpiCards stats={mockStats} isConnected={false} />)
    expect(screen.getByText('Reconnecting…')).toBeInTheDocument()
  })
})