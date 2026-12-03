import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import { fileURLToPath } from 'node:url'

export default defineConfig(({ mode }) => ({
  plugins: [vue()],
  cacheDir: mode === 'test' ? '.vite-test.local' : undefined,
  server: {
    port: 5173,
    proxy: {
      '/api': { target: process.env.DEV_GATEWAY_URL || 'http://127.0.0.1:8080', changeOrigin: true }
    }
  },
  resolve: {
    alias: {
      '@': fileURLToPath(new URL('./src', import.meta.url))
    }
  }
}))
