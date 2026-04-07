// src/lib/queryClient.ts
import { QueryClient } from '@tanstack/react-query'
import { logger } from '@/logger'

// The QueryClient holds the global cache of all server state.
// Every useQuery call shares this cache — fetching the same data
// in two components does not result in two network requests.
//
// staleTime: how long a cached result is considered fresh (no refetch on mount).
//   30 seconds is right for product listings — new products won't appear within 30s.
//   Flash sale inventory uses WebSocket so it bypasses the cache entirely.
//
// gcTime (formerly cacheTime): how long unused data stays in memory.
//   5 minutes: if the user navigates away from ProductList and back within 5 min,
//   they see the cached data instantly while a background refetch runs.
//
// retry: false by default for 4xx errors (client errors are not transient).
//   retryDelay uses exponential backoff for 5xx errors (server errors may recover).
export const queryClient = new QueryClient({
  defaultOptions: {
    queries: {
      staleTime: 30_000,           // 30 seconds
      gcTime: 5 * 60 * 1000,      // 5 minutes
      refetchOnWindowFocus: true,  // Refetch when user switches back to the tab
      // Retry network errors up to 3 times with exponential backoff.
      // Do NOT retry 4xx (the error won't resolve by retrying the same request).
      retry: (failureCount, error) => {
        if (error instanceof Response && error.status < 500) return false
        return failureCount < 3
      },
      retryDelay: (attempt) => Math.min(1000 * 2 ** attempt, 30_000),
    },
    mutations: {
      // Log all mutation errors centrally so Loki captures them.
      onError: (error) => {
        logger.error('Mutation failed', {
          error: error instanceof Error ? error.message : String(error),
        })
      },
    },
  },
})