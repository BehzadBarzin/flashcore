// vite.config.ts
import { defineConfig } from 'vite'
import react from '@vitejs/plugin-react'
import tailwindcss from '@tailwindcss/vite'

export default defineConfig({
  plugins: [react(), tailwindcss()],
  server: {
    port: 5174,  // Different port from flashcore-store (5173)
    proxy: {
      '/api': {
        target: 'http://localhost:8080', // API Gateway
        changeOrigin: true,
      },
      // Analytics WebSocket connects to analytics-service directly.
      // In production, route through the Gateway for uniform auth enforcement.
      '/analytics-ws': {
        target: 'http://localhost:8086',
        ws: true,
        changeOrigin: true,
        rewrite: (path) => path.replace(/^\\/analytics-ws/, '/ws'),
      },
    },
  },
  test: {
    environment: 'jsdom',
    setupFiles: ['./src/test/setup.ts'],
    globals: true,
  },
})