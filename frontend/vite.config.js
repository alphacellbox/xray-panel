import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'
import { browserApi } from './dashboard.mjs'

function installApi(server) {
  server.middlewares.use((req, res, next) => {
    if (req.url.startsWith('/api/')) return browserApi(req, res)
    next()
  })
}

// https://vite.dev/config/
export default defineConfig({
  server: { strictPort: true },
  plugins: [react(), { name: 'panel-api', configureServer: installApi, configurePreviewServer: installApi }],
})
