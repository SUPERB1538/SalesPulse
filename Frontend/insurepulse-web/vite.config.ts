import { resolve } from 'node:path'
import react from '@vitejs/plugin-react'
import { defineConfig, loadEnv } from 'vite'

export default defineConfig(({ mode }) => {
  // Only read the two development ports. Never expose the repository .env to the SPA.
  const env = loadEnv(mode, resolve(import.meta.dirname, '../..'), ['WEB_PORT', 'API_PORT'])
  const api = 'http://127.0.0.1:' + (env.API_PORT || '8080')
  const server = {
    host: '127.0.0.1',
    port: Number(env.WEB_PORT || 5173),
    strictPort: true,
    proxy: { '/api/': { target: api, changeOrigin: true } },
  }
  return {
    plugins: [react()],
    define: { 'import.meta.env.VITE_API_BASE_URL': JSON.stringify(api) },
    server,
    preview: server,
  }
})
