// The PR route mounted whole (wave M3 review, FIX-17): the trail, the symbol panel and the add-finding form are
// the route's own wiring, so removing any of them must fail here. The `-` keeps this file out of the route tree
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import {
  createMemoryHistory,
  createRootRoute,
  createRoute,
  createRouter,
  Outlet,
  RouterProvider,
  type AnyRoute,
} from '@tanstack/react-router'
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import type { ReactNode } from 'react'
import type { Middleware } from 'openapi-fetch'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { apiClient } from '../api/client'
import { trail } from '../features/code'
import type { DiffActions } from '../features/diff'
import { CODE_MOCK_SHA, SERVICE_PATH, codeMockFile } from '../mocks/code'
import { DIFF_MOCK_BASE, DIFF_MOCK_HEAD, DIFF_MOCK_PR } from '../mocks/diff'

// React Flow measures nodes with a ResizeObserver, which happy-dom does not drive (the Flow tab, UI-8)
class StillResizeObserver {
  observe() {}
  unobserve() {}
  disconnect() {}
}
vi.stubGlobal('ResizeObserver', StillResizeObserver)

/** What the route hands the diff workspace. The workspace itself needs Monaco, which happy-dom can't load. */
const workspace = vi.hoisted(() => ({
  code: undefined as
    Pick<DiffActions, 'navigateCode' | 'showSymbol' | 'followCursor' | 'addFinding'> | undefined,
}))

vi.mock('../features/diff', () => ({
  DiffWorkspace: ({
    code,
    toolbarStart,
  }: {
    code: typeof workspace.code
    toolbarStart: ReactNode
  }) => {
    workspace.code = code
    return <div data-testid="workspace">{toolbarStart}</div>
  },
}))

const { Route: PrRoute } = await import('./prs.$number')

// The mocks are the app's, served by the server in test-setup.ts. Lookups are counted as the page sends them
const definitions: string[] = []
/** The `impact` flag as `/api/meta` answers it: the mock has it on. */
let impact = true
const counting: Middleware = {
  onRequest({ request }) {
    if (request.url.includes('/definition')) definitions.push(new URL(request.url).search)
    return request
  },
  async onResponse({ request, response }) {
    if (impact || new URL(request.url).pathname !== '/api/meta') return response
    const meta = await response.json()
    return Response.json({ ...meta, features: { ...meta.features, impact: false } })
  },
}
beforeEach(() => {
  trail.clear()
  workspace.code = undefined
  definitions.length = 0
  impact = true
  apiClient.use(counting)
})
afterEach(() => apiClient.eject(counting))

function mountPrPage() {
  const root = createRootRoute({ component: () => <Outlet /> })
  // As the generated route tree attaches it
  const pr = PrRoute.update({
    id: '/prs/$number',
    path: '/prs/$number',
    getParentRoute: () => root,
  } as never) as unknown as AnyRoute
  const code = createRoute({
    getParentRoute: () => root,
    path: '/code/$sha/$',
    component: () => <div data-testid="code-screen" />,
  })
  const history = createMemoryHistory({ initialEntries: [`/prs/${DIFF_MOCK_PR}`] })
  const router = createRouter({ routeTree: root.addChildren([pr, code]), history })
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  render(
    <QueryClientProvider client={client}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  )
  return { router, history }
}

const position = (line: number, name: string) => ({
  sha: CODE_MOCK_SHA,
  path: SERVICE_PATH,
  line,
  column: codeMockFile(SERVICE_PATH)[line - 1].indexOf(name) + 2,
})

async function ready() {
  await waitFor(() => expect(workspace.code).toBeDefined())
  // The meta answer says edits are open, so the add-finding handler is there
  await waitFor(() => expect(workspace.code?.addFinding).toBeDefined())
  return workspace.code!
}

describe('the PR route', () => {
  it('counts the open findings in the header, as the app sends no counts (first look, 2026-12-10)', async () => {
    mountPrPage()
    await ready()
    const header = screen.getByRole('banner')
    expect(
      await within(header).findByRole('img', {
        name: '1 blocker, 2 warnings, 2 suggestions, 1 nit',
      }),
    ).toBeInTheDocument()
  })

  it('has the trail and the symbol panel in the Symbol tab', async () => {
    mountPrPage()
    await ready()
    fireEvent.click(screen.getByRole('tab', { name: 'Symbol' }))
    expect(await screen.findByRole('navigation', { name: 'Trail' })).toBeTruthy()
    expect(screen.getByRole('complementary', { name: 'Symbol' })).toBeTruthy()
  })

  it('keeps the PR page on the trail and in the history when F12 leaves it (UI4-4)', async () => {
    const { router, history } = mountPrPage()
    const code = await ready()
    const from = { sha: DIFF_MOCK_HEAD, path: 'a/B.java', line: 7, column: 3 }
    act(() => code.followCursor!(from))
    act(() => code.navigateCode!({ sha: DIFF_MOCK_HEAD, path: 'a/C.java', line: 12 }))
    await screen.findByTestId('code-screen')
    const { entries, index } = trail.getSnapshot()
    expect(entries.map((e) => e.pr)).toEqual([DIFF_MOCK_PR, undefined])
    expect(entries[0]).toMatchObject({ path: 'a/B.java', line: 7 })
    expect(index).toBe(1)
    // The browser's back returns to the PR page
    act(() => history.back())
    await waitFor(() => expect(router.state.location.pathname).toBe(`/prs/${DIFF_MOCK_PR}`))
  })

  it('carries the merge-base as base when F12 leaves the diff for the head (N21-8)', async () => {
    const { router } = mountPrPage()
    const code = await ready()
    act(() => code.navigateCode!({ sha: DIFF_MOCK_HEAD, path: 'a/C.java', line: 12 }))
    await screen.findByTestId('code-screen')
    expect(router.state.location.pathname).toBe(`/code/${DIFF_MOCK_HEAD}/a/C.java`)
    expect(router.state.location.search).toEqual({ base: DIFF_MOCK_BASE })
    expect(router.state.location.hash).toBe('L12')
    // The trail keeps it too, so Back and Forward come back to a file that still compares
    expect(trail.getSnapshot().entries[1]).toMatchObject({ path: 'a/C.java', base: DIFF_MOCK_BASE })
  })

  it('opens "View the file" through the router with the PR on the trail (N21-8)', async () => {
    const { router, history } = mountPrPage()
    const code = await ready()
    act(() => code.navigateCode!({ sha: DIFF_MOCK_HEAD, path: 'a/B.java', base: DIFF_MOCK_BASE }))
    await screen.findByTestId('code-screen')
    expect(router.state.location.search).toEqual({ base: DIFF_MOCK_BASE })
    expect(trail.getSnapshot().entries.map((e) => e.pr)).toEqual([DIFF_MOCK_PR, undefined])
    act(() => history.back())
    await waitFor(() => expect(router.state.location.pathname).toBe(`/prs/${DIFF_MOCK_PR}`))
  })

  it('pushes a trail click from the PR page, so back returns to it (UI4-4)', async () => {
    trail.visit({ sha: DIFF_MOCK_HEAD, path: 'a/B.java', line: 7, pr: DIFF_MOCK_PR })
    trail.visit({ sha: DIFF_MOCK_HEAD, path: 'a/C.java', line: 12 })
    trail.back()
    const { router, history } = mountPrPage()
    await ready()
    fireEvent.click(screen.getByRole('tab', { name: 'Symbol' }))
    const bar = await screen.findByRole('navigation', { name: 'Trail' })
    fireEvent.click(within(bar).getByRole('button', { name: /C\.java:12/ }))
    await screen.findByTestId('code-screen')
    expect(router.state.location.pathname).toBe(`/code/${DIFF_MOCK_HEAD}/a/C.java`)
    act(() => history.back())
    await waitFor(() => expect(router.state.location.pathname).toBe(`/prs/${DIFF_MOCK_PR}`))
  })

  it('follows the cursor into the symbol panel only once it rests (UI4-4)', async () => {
    mountPrPage()
    const code = await ready()
    fireEvent.click(screen.getByRole('tab', { name: 'Symbol' }))
    act(() => code.followCursor!(position(16, 'dao')))
    act(() => code.followCursor!(position(15, 'findById')))
    await new Promise((resolve) => setTimeout(resolve, 100))
    expect(definitions).toEqual([])
    const panel = screen.getByRole('complementary', { name: 'Symbol' })
    await within(panel).findByText('ExperimentService.findById(long, long)')
    // Only the place it rested at was looked up
    expect(definitions).toHaveLength(1)
    expect(definitions[0]).toContain('line=15')
  })

  it('shows a context menu action in the panel at once', async () => {
    mountPrPage()
    const code = await ready()
    act(() => code.showSymbol!('callers', position(15, 'findById')))
    // A menu action shows the Symbol tab
    expect(await screen.findByRole('tab', { name: 'Symbol', selected: true })).toBeTruthy()
    const panel = screen.getByRole('complementary', { name: 'Symbol' })
    await within(panel).findByText('ExperimentService.findById(long, long)')
    const callers = within(panel).getByText('Callers', { selector: 'summary' }).closest('details')!
    expect(callers.hasAttribute('open')).toBe(true)
  })

  it('opens the add-finding form on the lines picked in the diff', async () => {
    mountPrPage()
    const code = await ready()
    act(() =>
      code.addFinding!({
        path: 'a/B.java',
        side: 'HEAD',
        lines: { start: 3, end: 5 },
        head: DIFF_MOCK_HEAD,
      }),
    )
    expect(await screen.findByRole('form', { name: 'Add finding' })).toBeTruthy()
  })
})

// The Plan panel and the Flow tab (UI-8), behind the `impact` flag
describe('the PR route with the plan', () => {
  it('has the Plan panel above the files, and the Flow tab tracing the unit chosen', async () => {
    const { router } = mountPrPage()
    await ready()
    const plan = await screen.findByRole('region', { name: 'Plan' })
    const files = screen.getByRole('heading', { name: 'Files', level: 2 })
    expect(plan.compareDocumentPosition(files) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
    const units = await within(plan).findByRole('list', { name: 'Review units' })
    fireEvent.click(within(units).getAllByRole('button', { expanded: false })[0])
    fireEvent.click(within(units).getByRole('button', { name: /^ExperimentService\.save/ }))
    expect(await screen.findByRole('tab', { name: 'Flow', selected: true })).toBeTruthy()
    await waitFor(() => expect(router.state.location.search).toEqual({ tab: 'flow' }))
    expect(await screen.findByRole('region', { name: 'Flow' })).toBeTruthy()
    expect(document.querySelector('.plan-flow-title')?.textContent).toBe('ExperimentService.save')
  })

  it('has neither while the impact flag is off', async () => {
    impact = false
    mountPrPage()
    await ready()
    await new Promise((resolve) => setTimeout(resolve, 50))
    expect(screen.queryByRole('region', { name: 'Plan' })).toBeNull()
    expect(screen.queryByRole('tab', { name: 'Flow' })).toBeNull()
  })
})

// Explain (UI-9), behind the same flag: opt-in, one click or `x` away, the diff staying the default view
describe('the PR route with Explain', () => {
  const explainPosts = (spy: { mock: { calls: unknown[][] } }) =>
    spy.mock.calls.filter(([path]) => path === '/api/prs/{n}/explain').length
  const key = (k: string) =>
    act(() => {
      fireEvent.keyDown(document.body, { key: k })
    })
  /** The screen is a lazy chunk: its first load in a run takes a moment. */
  const lazily = { timeout: 5000 }
  // The story map lays out in a web worker, which happy-dom has none of: one that never answers
  class SilentWorker {
    postMessage() {}
    terminate() {}
    addEventListener() {}
    removeEventListener() {}
  }
  const host = globalThis as { Worker?: unknown }
  const worker = host.Worker
  beforeEach(() => {
    host.Worker = SilentWorker
  })
  afterEach(() => {
    host.Worker = worker
  })

  it('opens Explain from its button above the plan, and Escape gives the pane back', async () => {
    const posts = vi.spyOn(apiClient, 'POST')
    const { router } = mountPrPage()
    await ready()
    const button = await screen.findByRole('button', { name: 'Explain' })
    const plan = await screen.findByRole('region', { name: 'Plan' })
    expect(button.compareDocumentPosition(plan) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
    // Opt-in: the page opens on the findings, with no Explain tab
    expect(screen.queryByRole('tab', { name: 'Explain' })).toBeNull()
    expect(screen.getByRole('tab', { name: /Findings/, selected: true })).toBeTruthy()

    fireEvent.click(button)
    expect(await screen.findByRole('tab', { name: 'Explain', selected: true })).toBeTruthy()
    await waitFor(() => expect(router.state.location.search).toEqual({ tab: 'explain' }))
    expect(await screen.findByRole('heading', { name: 'What this PR does' }, lazily)).toBeTruthy()
    expect(await screen.findByRole('list', { name: /Call tree of/ }, lazily)).toBeTruthy()
    // Opening it costs nothing: the explanation runs only on its own button
    expect(explainPosts(posts)).toBe(0)

    key('Escape')
    await waitFor(() => expect(screen.queryByRole('tab', { name: 'Explain' })).toBeNull())
    expect(router.state.location.search.tab).toBeUndefined()
    posts.mockRestore()
  })

  it('opens with x, and keeps the story it moves to in the URL', async () => {
    const { router } = mountPrPage()
    await ready()
    await screen.findByRole('button', { name: 'Explain' })
    key('x')
    expect(await screen.findByRole('tab', { name: 'Explain', selected: true })).toBeTruthy()
    await screen.findByRole('list', { name: /Call tree of/ }, lazily)
    key('ArrowDown')
    await waitFor(() =>
      expect(router.state.location.search).toMatchObject({ tab: 'explain', story: 'S2' }),
    )
    expect(document.querySelector('.explain')).toHaveAttribute('data-story', 'S2')
  })

  it('has no way in while the impact flag is off', async () => {
    impact = false
    const { router } = mountPrPage()
    await ready()
    await new Promise((resolve) => setTimeout(resolve, 50))
    expect(screen.queryByRole('button', { name: 'Explain' })).toBeNull()
    key('x')
    await new Promise((resolve) => setTimeout(resolve, 50))
    expect(router.state.location.search.tab).toBeUndefined()
  })
})
