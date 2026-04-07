// src/lib/queryClient.ts
import { QueryClient } from '@tanstack/react-query'

export const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      // Analytics data is expected to be stale quickly — operators want
      // the freshest possible aggregates. staleTime=0 means every time
      // the component mounts or the window regains focus, a background
      // refetch is triggered, keeping the historical charts current.
      staleTime: 0,
      gcTime: 2 * 60 * 1000, // 2 minutes
      retry: (failureCount, error) => {
        if (error instanceof Response && error.status < 500) return false
        return failureCount < 2
      },
    },
  },
})