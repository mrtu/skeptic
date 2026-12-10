// The app sets <html data-theme> before the first render, so the page never paints in the wrong theme
import { createRootRoute, createRouter } from '@tanstack/react-router'
import { describe, expect, it, vi } from 'vitest'
import { renderApp } from './bootstrap'
import { THEME_STORAGE_KEY } from './theme'

const seen = vi.hoisted(() => ({ themeAtRender: undefined as string | undefined, rendered: false }))

vi.mock('react-dom/client', () => ({
  createRoot: () => ({
    render: () => {
      seen.rendered = true
      seen.themeAtRender = document.documentElement.dataset.theme
    },
  }),
}))

describe('renderApp', () => {
  it('applies the stored theme before rendering', async () => {
    delete document.documentElement.dataset.theme
    window.localStorage.setItem(THEME_STORAGE_KEY, 'dark')
    const router = createRouter({ routeTree: createRootRoute() })
    await renderApp(router, document.createElement('div'))
    expect(seen.rendered).toBe(true)
    expect(seen.themeAtRender).toBe('dark')
    window.localStorage.clear()
  })
})
