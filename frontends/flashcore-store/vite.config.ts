// vite.config.ts
import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'
import tailwindcss from '@tailwindcss/vite'

// Vite 6 introduces the Environment API which separates client and server
// module graphs. For a pure SPA, we use only the client environment.
// The proxy configuration below is critical for development: without it,
// fetch('/api/...') from the browser would hit the Vite dev server (port 5173)
// and get a 404. The proxy forwards /api requests to the Spring API Gateway.
export default defineConfig({
  plugins: [
    react(),
    // Tailwind v4 ships as a Vite plugin — no postcss.config.js needed.
    // It processes CSS at build time via a Rust-based engine (Lightning CSS),
    // ~35% faster than the PostCSS pipeline used in v3.
    tailwindcss(),
  ],
  server: {
    port: 5173,
    proxy: {
      // All API calls are proxied to the Gateway. The frontend never
      // knows the individual service ports — the Gateway is the single
      // entry point, which is exactly why we built it.
      '/api': {
        target: '<http://localhost:8080>',
        changeOrigin: true,
      },
      // WebSocket connections must also be proxied.
      // ws: true tells Vite to upgrade the proxy connection to WebSocket.
      '/ws': {
        target: '<http://localhost:8085>', // inventory-service WebSocket
        ws: true,
        changeOrigin: true,
      },
      '/analytics-ws': {
        target: '<http://localhost:8086>', // analytics-service WebSocket
        ws: true,
        changeOrigin: true,
      },
    },
  },
  test: {
    // Vitest runs in jsdom environment by default for component tests.
    // 'happy-dom' is a faster alternative but has minor API gaps.
    // jsdom is the safer choice for @testing-library/react compatibility.
    environment: 'jsdom',
    setupFiles: ['./src/test/setup.ts'],
    globals: true,
  },
})