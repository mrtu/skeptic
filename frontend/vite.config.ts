import { execSync } from 'node:child_process'
import { TanStackRouterVite } from '@tanstack/router-plugin/vite'
import react from '@vitejs/plugin-react'
import { defineConfig } from 'vite'

function gitSha(): string {
  try {
    const head = execSync('git rev-parse --short HEAD', { encoding: 'utf8' }).trim()
    const dirty = execSync('git status --porcelain', { encoding: 'utf8' }).trim() !== ''
    return dirty ? `${head}+` : head
  } catch {
    return 'unknown'
  }
}

export default defineConfig({
  plugins: [TanStackRouterVite(), react()],
  define: {
    __BUILD_SHA__: JSON.stringify(gitSha()),
  },
  build: {
    rollupOptions: {
      external: (id) => {
        // Exclude mockServiceWorker.js from production bundle
        return id.includes('mockServiceWorker.js')
      },
    },
  },
  server: {
    proxy: {
      '/api': process.env.SKEPTIC_BACKEND ?? 'http://127.0.0.1:7779',
      '/mcp': process.env.SKEPTIC_BACKEND ?? 'http://127.0.0.1:7779',
    },
  },
  worker: {
    format: 'es',
  },
})
