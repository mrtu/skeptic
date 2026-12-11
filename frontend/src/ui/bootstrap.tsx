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
 * The app's query client. Mutations run whatever the browser says of the network (wave THR review, T6-5): the API is
 * on loopback, so "offline" says nothing about it, and the default would hold a Send during a Wi-Fi drop and replay
 * it, a paid reply, minutes later, perhaps after its finding was closed.
 */
export function createQueryClient(): QueryClient {
  return new QueryClient({ defaultOptions: { mutations: { networkMode: 'always' } } })
}

/**
 * Starts the app. The theme goes on `<html data-theme>` first, before anything renders. The first paint comes before
 * this module runs, so `public/theme-boot.js`, a classic script in `index.html`'s head, sets the same theme before it
 * (UX6-8): `initTheme` then only confirms it and adds the choice and the listeners.
 */
export async function renderApp(router: AnyRouter, root: HTMLElement): Promise<void> {
  initTheme()
  await enableMocking()
  const queryClient = createQueryClient()
  createRoot(root).render(
    <StrictMode>
      <QueryClientProvider client={queryClient}>
        <RouterProvider router={router} />
      </QueryClientProvider>
    </StrictMode>,
  )
}
