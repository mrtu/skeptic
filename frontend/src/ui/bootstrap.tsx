import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { RouterProvider, type AnyRouter } from '@tanstack/react-router'
import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { initTheme } from './theme'

async function enableMocking() {
  if (import.meta.env.VITE_USE_MOCK !== '1') {
    return
  }
  const { worker } = await import('../mocks/browser')
  return worker.start({ onUnhandledRequest: 'bypass' })
}

/**
 * Starts the app. The theme goes on `<html data-theme>` first, before anything renders, so the page never paints in
 * the wrong one. A module script runs after parsing and is not inline, so the CSP needs nothing: until it runs, the
 * CSS follows the system setting.
 */
export async function renderApp(router: AnyRouter, root: HTMLElement): Promise<void> {
  initTheme()
  await enableMocking()
  const queryClient = new QueryClient()
  createRoot(root).render(
    <StrictMode>
      <QueryClientProvider client={queryClient}>
        <RouterProvider router={router} />
      </QueryClientProvider>
    </StrictMode>,
  )
}
