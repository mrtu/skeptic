import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import {
  createMemoryHistory,
  createRootRoute,
  createRoute,
  createRouter,
  Outlet,
  RouterProvider,
} from '@tanstack/react-router'
import { act, fireEvent, render } from '@testing-library/react'
import type { ReactNode } from 'react'
import { ShortcutRegistry, ShortcutRegistryContext } from '../../ui'

/**
 * Mounts a screen at `/` (or a job page at `/jobs/$id`) with the routes it links to, a fresh query client and
 * a fresh shortcut registry, so tests never share state.
 */
export function mountScreen(
  Screen: () => ReactNode,
  { at = '/', path = '/' }: { at?: string; path?: string } = {},
) {
  const root = createRootRoute({ component: () => <Outlet /> })
  const stub = (p: string) =>
    createRoute({ getParentRoute: () => root, path: p, component: () => <p>{`page ${p}`}</p> })
  const screen = createRoute({ getParentRoute: () => root, path, component: Screen })
  const others = ['/', '/prs/$number', '/jobs', '/jobs/$id'].filter((p) => p !== path).map(stub)
  const router = createRouter({
    routeTree: root.addChildren([screen, ...others]),
    history: createMemoryHistory({ initialEntries: [at] }),
  })
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  })
  const registry = new ShortcutRegistry()
  const view = render(
    <ShortcutRegistryContext.Provider value={registry}>
      <QueryClientProvider client={client}>
        <RouterProvider router={router} />
      </QueryClientProvider>
    </ShortcutRegistryContext.Provider>,
  )
  return { ...view, router, client, registry }
}

/** A key pressed where focus is, as the shortcut registry hears it. */
export function press(key: string) {
  act(() => {
    fireEvent.keyDown(document.activeElement ?? document.body, { key })
  })
}

/** Text that must stay text: markup, a script link, ANSI escapes and bidi overrides. */
export const HOSTILE =
  '<img src=x onerror=alert(1)><script>alert(2)</script> [x](javascript:alert(3)) \u001b[31mred\u001b[0m ‮evil‬'

/** No element the hostile text could have made, and no script link. */
export function expectInert(container: HTMLElement = document.body) {
  if (container.querySelector('img, script, iframe, object, embed')) {
    throw new Error('Hostile text became markup')
  }
  for (const a of container.querySelectorAll('a[href]')) {
    if (/^\s*javascript:/i.test(a.getAttribute('href') ?? '')) {
      throw new Error(`A javascript: link was rendered: ${a.outerHTML}`)
    }
  }
}
