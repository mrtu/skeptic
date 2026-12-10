import { createHash } from 'node:crypto'
import { defineConfig, devices } from '@playwright/test'

// Each checkout gets its own port, derived from its path, and never reuses a running server: two gates in two
// worktrees run e2e at once under bin/build-slot, and a reused server would be the other worktree's build.
const port =
  Number(process.env.E2E_PORT) ||
  17780 + (createHash('sha256').update(process.cwd()).digest().readUInt16BE(0) % 2000)
process.env.E2E_PORT = String(port)

export default defineConfig({
  testDir: './e2e',
  fullyParallel: true,
  forbidOnly: !!process.env.CI,
  retries: process.env.CI ? 2 : 0,
  workers: process.env.CI ? 1 : undefined,
  reporter: 'html',
  use: {
    baseURL: `http://127.0.0.1:${port}`,
    trace: 'on-first-retry',
  },
  projects: [
    {
      name: 'chromium',
      use: { ...devices['Desktop Chrome'] },
    },
  ],
  webServer: {
    command: 'node e2e/server.mjs',
    port,
    reuseExistingServer: false,
    env: { E2E_PORT: String(port) },
  },
})
