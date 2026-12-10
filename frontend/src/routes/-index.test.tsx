// The queue route mounted whole: its filter tab lives in the URL. The `-` keeps this file out of the route tree
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import {
  createMemoryHistory,
  createRootRoute,
  createRoute,
  createRouter,
  Outlet,
  RouterProvider,
} from '@tanstack/react-router'
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { ShortcutRegistry, ShortcutRegistryContext } from '../ui'
import { Route as QueueRoute } from './index'

function mountQueue(at: string) {
  const root = createRootRoute({ component: () => <Outlet /> })
  const queue = QueueRoute.update({ id: '/', path: '/', getParentRoute: () => root } as never)
  const pr = createRoute({ getParentRoute: () => root, path: '/prs/$number' })
  const router = createRouter({
    routeTree: root.addChildren([queue, pr]),
    history: createMemoryHistory({ initialEntries: [at] }),
  })
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  render(
    <ShortcutRegistryContext.Provider value={new ShortcutRegistry()}>
      <QueryClientProvider client={client}>
        <RouterProvider router={router} />
      </QueryClientProvider>
    </ShortcutRegistryContext.Provider>,
  )
  return router
}

describe('the queue route', () => {
  it('opens on the filter the URL names and keeps the choice in the URL', async () => {
    const router = mountQueue('/?filter=stale')
    const tabs = await screen.findByRole('tablist', { name: 'Filter PRs by review freshness' })
    expect(within(tabs).getByRole('tab', { selected: true })).toHaveTextContent('Stale3')
    await waitFor(() => expect(screen.getAllByRole('row')).toHaveLength(4))
    fireEvent.click(within(tabs).getByRole('tab', { name: /Reviewed/ }))
    await waitFor(() => expect(router.state.location.search).toEqual({ filter: 'reviewed' }))
    fireEvent.click(within(tabs).getByRole('tab', { name: /All/ }))
    await waitFor(() => expect(router.state.location.search).toEqual({}))
  })

  it('reads an unknown filter as All', async () => {
    mountQueue('/?filter=%3Cscript%3E')
    const tabs = await screen.findByRole('tablist', { name: 'Filter PRs by review freshness' })
    await waitFor(() =>
      expect(within(tabs).getByRole('tab', { selected: true })).toHaveTextContent('All6'),
    )
  })
})
