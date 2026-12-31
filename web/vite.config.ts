import { defineConfig, loadEnv } from 'vite'
import react from '@vitejs/plugin-react'

// The browser talks only to Vite (:5173). Vite forwards /ws to the Spring app (:8080).
// API_URL picks another server, e.g. API_URL=http://localhost:8081 npm run dev.
export default defineConfig(({ mode }) => {
  const api = loadEnv(mode, '.', 'API_').API_URL || 'http://localhost:8080'
  return {
    plugins: [react()],
    server: { proxy: { '/ws': { target: api, ws: true } } },
  }
})
