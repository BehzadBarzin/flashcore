// src/main.tsx
//
// CRITICAL: instrumentation.ts must be the FIRST import.
// The OTel SDK patches window.fetch when it loads. If React loads first,
// the initial fetch calls (QueryClient prefetch, auth check) are not traced.
import './instrumentation'

import React from 'react'
import ReactDOM from 'react-dom/client'
import { QueryClientProvider } from '@tanstack/react-query'
import { ReactQueryDevtools } from '@tanstack/react-query-devtools'
import App from './App'
import { queryClient } from './lib/queryClient'
import './index.css'

ReactDOM.createRoot(document.getElementById('root')!).render(
  <React.StrictMode>
    <QueryClientProvider client={queryClient}>
      <App />
      {/* ReactQueryDevtools only renders in development builds.
          It shows the cache state, active queries, and mutation history —
          invaluable for debugging stale data or unnecessary refetches. */}
      <ReactQueryDevtools initialIsOpen={false} />
    </QueryClientProvider>
  </React.StrictMode>,
)