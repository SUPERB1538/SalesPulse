import { resolve } from 'node:path'
import react from '@vitejs/plugin-react'
import { defineConfig, loadEnv } from 'vite'

export default defineConfig(({ mode }) => {
  // Inject only public endpoint settings, never the repository credentials.
  const env = loadEnv(mode, resolve(import.meta.dirname, '../..'),
    ['WEB_PORT', 'API_PORT', 'KEYCLOAK_PORT', 'KEYCLOAK_REALM'])
  const api = 'http://127.0.0.1:' + (env.API_PORT || '8080')
  const server = {
    host: '127.0.0.1',
    port: Number(env.WEB_PORT || 5173),
    strictPort: true,
    proxy: { '/api/': { target: api, changeOrigin: true } },
  }
  return {
    plugins: [react()],
    define: {
      'import.meta.env.VITE_API_BASE_URL': JSON.stringify(api),
      'import.meta.env.VITE_AUTH_URL': JSON.stringify('http://127.0.0.1:' + (env.KEYCLOAK_PORT || '8081')),
      'import.meta.env.VITE_AUTH_REALM': JSON.stringify(env.KEYCLOAK_REALM || 'insurepulse'),
    },
    server,
    preview: server,
  }
})
