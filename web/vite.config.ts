/// <reference types="vitest/config" />
import path from 'node:path'
import tailwindcss from '@tailwindcss/vite'
import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

// Dev server: http://localhost:5174, API proxied to the Spring backend on 8082 (same-origin cookies, SSE unbuffered).
// 127.0.0.1 rather than localhost: compose publishes the API on the IPv4 loopback only.
// MIZAN_API_URL points the proxy elsewhere (for example a contract stub) without touching this file.
const apiTarget = process.env.MIZAN_API_URL ?? 'http://127.0.0.1:8082'

export default defineConfig({
  plugins: [react(), tailwindcss()],
  resolve: {
    alias: { '@': path.resolve(import.meta.dirname, './src') },
  },
  server: {
    port: 5174,
    strictPort: true,
    proxy: {
      '/api': { target: apiTarget, changeOrigin: false },
    },
  },
  build: {
    rolldownOptions: {
      output: {
        codeSplitting: {
          groups: [
            // React, the router and the query cache change rarely: one long-cached vendor chunk beside the app code.
            {
              name: 'vendor-react',
              test: /[\\/]node_modules[\\/](react|react-dom|scheduler|react-router|@tanstack[\\/](query-core|react-query))[\\/]/,
              priority: 20,
            },
          ],
        },
      },
    },
  },
  test: {
    // Pure helpers run in node; component tests opt into jsdom with a `// @vitest-environment jsdom` first line.
    environment: 'node',
    include: ['src/**/*.test.{ts,tsx}'],
  },
})
