// The Flow tab on the plan (UI-8 mounting UI-5's FlowPanel): it traces the unit in focus at the plan's head, and a
// node chosen on the graph marks its unit and takes the diff to its lines. The graph is the Flow mock's, served at
// the workspace head for the plan's symbols (src/mocks/plan.ts)
import { act, fireEvent, renderHook, screen, waitFor, within } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import ELK from 'elkjs/lib/elk.bundled.js'
import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import type { ReactNode } from 'react'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import { DIFF_MOCK_PR } from '../../mocks/diff'
import { FLOW } from '../../mocks/flow'
import { handlers } from '../../mocks/handlers'
import { MOCK_META } from '../../mocks/meta'
import { bundleOf, planHandlers } from '../../mocks/plan'
import { mountScreen } from '../jobs/test-utils'
import type { WorkspaceSearch } from '../workspace'
import { PlanFlow } from './PlanFlow'
import type { PlanFocus } from './PlanPanel'
import { FLOW_TAB, usePlanWorkspace } from './usePlanWorkspace'

const server = setupServer(...planHandlers, ...handlers)
beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
afterEach(() => server.resetHandlers())
afterAll(() => server.close())

// React Flow measures nodes with a ResizeObserver, which happy-dom does not drive
class StillResizeObserver {
  observe() {}
  unobserve() {}
  disconnect() {}
}
vi.stubGlobal('ResizeObserver', StillResizeObserver)

const elk = new ELK()

function mount(focus: PlanFocus) {
  const jump = { toLines: vi.fn(() => true) }
  const onFocus = vi.fn()
  const view = mountScreen(() => (
    <PlanFlow pr={DIFF_MOCK_PR} focus={focus} onFocus={onFocus} jump={jump} flowProps={{ elk }} />
  ))
  return { ...view, jump, onFocus }
}

const nodeEl = (container: HTMLElement, id: string) =>
  container.querySelector<HTMLElement>(`.flow-node[data-symbol="${CSS.escape(id)}"]`)

describe('PlanFlow', () => {
  it('traces the riskiest unit’s first symbol when nothing is in focus', async () => {
    mount({})
    const flow = await screen.findByRole('region', { name: 'Flow' })
    expect(within(flow).getByRole('heading', { level: 2 }).textContent).toBe(
      'ExperimentService.save(Experiment, OrgId)',
    )
    expect(document.querySelector('.plan-flow-title')?.textContent).toBe('ExperimentService.save')
  })

  it('traces the focused unit, and offers its other symbols', async () => {
    const { onFocus } = mount({ unit: 'U1', symbol: FLOW.guard, trace: FLOW.guard })
    const flow = await screen.findByRole('region', { name: 'Flow' })
    expect(within(flow).getByRole('heading', { level: 2 }).textContent).toMatch(
      /^OrgGuard\.require/,
    )
    const symbols = screen.getByRole('group', { name: 'Symbol to trace' })
    fireEvent.click(within(symbols).getByRole('button', { name: /ExperimentService\.save/ }))
    expect(onFocus).toHaveBeenCalledWith({ unit: 'U1', symbol: FLOW.save, trace: FLOW.save })
  })

  it('selects a node: its unit is marked and the diff goes to its lines, the trace stays', async () => {
    const { container, jump, onFocus } = mount({ unit: 'U1' })
    await waitFor(() => expect(nodeEl(container, FLOW.saveMutation)).not.toBeNull(), {
      timeout: 5000,
    })
    act(() =>
      fireEvent.click(nodeEl(container, FLOW.saveMutation)!.querySelector('.flow-node-main')!),
    )
    expect(onFocus).toHaveBeenLastCalledWith({
      unit: 'U2',
      symbol: FLOW.saveMutation,
      trace: FLOW.save,
    })
    const where = bundleOf('U2').symbols![0]
    expect(jump.toLines).toHaveBeenCalledWith(where.path, 'HEAD', {
      start: where.startLine,
      end: where.endLine,
    })
  })

  it('says why there is nothing to trace for a unit without symbols', async () => {
    mount({ unit: 'U4' })
    expect(await screen.findByText('Nothing to trace')).toBeTruthy()
    expect(screen.getByText(/the index was not ready/)).toBeTruthy()
  })

  it('says when there is no plan to trace', async () => {
    server.use(
      http.get('/api/prs/:n/units', () =>
        HttpResponse.json({ status: 404, title: 'Not Found' }, { status: 404 }),
      ),
    )
    mount({})
    expect(await screen.findByText('No plan to trace')).toBeTruthy()
  })
})

describe('usePlanWorkspace', () => {
  function wrapper({ children }: { children: ReactNode }) {
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
    return <QueryClientProvider client={client}>{children}</QueryClientProvider>
  }

  it('gives the Plan panel and the Flow tab behind the impact flag', async () => {
    const { result } = renderHook(() => usePlanWorkspace(DIFF_MOCK_PR, {}, vi.fn()), { wrapper })
    await waitFor(() => expect(result.current.sidebar).toBeDefined())
    expect(result.current.tabs.map((t) => [t.id, t.label])).toEqual([[FLOW_TAB, 'Flow']])
  })

  it('gives nothing while the flag is off', async () => {
    server.use(
      http.get('/api/meta', () =>
        HttpResponse.json({ ...MOCK_META, features: { ...MOCK_META.features, impact: false } }),
      ),
    )
    const { result } = renderHook(() => usePlanWorkspace(DIFF_MOCK_PR, {}, vi.fn()), { wrapper })
    // Wait for the answer, then check the slots stay empty
    await new Promise((r) => setTimeout(r, 50))
    expect(result.current.sidebar).toBeUndefined()
    expect(result.current.tabs).toEqual([])
  })

  it('opens the Flow tab when a symbol is asked for in the plan', async () => {
    const onSearch = vi.fn()
    const search: WorkspaceSearch = { file: 'a/B.java' }
    const { result } = renderHook(() => usePlanWorkspace(DIFF_MOCK_PR, search, onSearch), {
      wrapper,
    })
    await waitFor(() => expect(result.current.sidebar).toBeDefined())
    // The panel inside its Suspense boundary (a lazy chunk)
    const panel = (
      result.current.sidebar as {
        props: { children: { props: { onFocus: (f: PlanFocus, flow: boolean) => void } } }
      }
    ).props.children
    act(() => panel.props.onFocus({ unit: 'U1', symbol: FLOW.save, trace: FLOW.save }, true))
    expect(onSearch).toHaveBeenCalledWith({ file: 'a/B.java', tab: FLOW_TAB }, { replace: true })
    act(() => panel.props.onFocus({ unit: 'U2' }, false))
    expect(onSearch).toHaveBeenCalledTimes(1)
  })
})
