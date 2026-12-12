// Explain (UI-9) on the 40-file mock PR: the plan mock's stories, the annotation mock's review on them, the
// explanation mock's notes and citations. The workspace around it is a recording resolver (what the diff is asked to
// show) and a centre pane with one diff line, as the workspace draws it
import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'
import ELK from 'elkjs/lib/elk.bundled.js'
import type { Middleware } from 'openapi-fetch'
import { useState } from 'react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import type { components } from '../../api/schema'
import { ANNOTATION_MOCK_ITEMS, codeRef } from '../../mocks/annotations'
import { DIFF_MOCK_BASE, DIFF_MOCK_HEAD, DIFF_MOCK_PR } from '../../mocks/diff'
import {
  EXPLAIN_MOCK,
  HOSTILE_EXPLAIN_MARK,
  HOSTILE_SUMMARY,
  resetExplainMock,
  SAVE_SITE,
} from '../../mocks/explain'
import { FLOW } from '../../mocks/flow'
import { apiClient } from '../../api/client'
import { MOCK_META } from '../../mocks/meta'
import { PLAN_MOCK, PLAN_STORIES } from '../../mocks/plan'
import { expectInert, mountScreen, press } from '../jobs/test-utils'
import { CodeRefResolverContext, formatCodeRef, type CodeRef, type CodeRefResolver } from '../refs'
import type { WorkspaceSearch } from '../workspace/search'
import ExplainView from './ExplainView'

type Annotation = components['schemas']['Annotation']

// The app's mocks answer (test-setup.ts). A test that needs another answer replaces one as the page receives it
const replaced: Middleware[] = []
function answer(method: 'GET' | 'POST', path: string, body: unknown, status = 200) {
  const middleware: Middleware = {
    onResponse({ request }) {
      if (request.method !== method || !new URL(request.url).pathname.endsWith(path))
        return undefined
      return Response.json(body, {
        status,
        headers: {
          'Content-Type': status >= 400 ? 'application/problem+json' : 'application/json',
        },
      })
    },
  }
  apiClient.use(middleware)
  replaced.push(middleware)
}
afterEach(() => {
  replaced.splice(0).forEach((m) => apiClient.eject(m))
  resetExplainMock()
})

// React Flow measures nodes with a ResizeObserver, which happy-dom does not drive
class StillResizeObserver {
  observe() {}
  unobserve() {}
  disconnect() {}
}
beforeEach(() => vi.stubGlobal('ResizeObserver', StillResizeObserver))

const elk = new ELK()
const S1 = PLAN_STORIES[0]
const index = (symbol: string, story = S1) => story.tree.find((n) => n.symbol === symbol)!.index

/** A resolver that records what each reference asks the workspace to open (REF-2). */
function recorder() {
  const opened: CodeRef[] = []
  const resolver: CodeRefResolver = {
    resolve: (ref) => ({ state: 'current', at: ref }),
    lookup: async (ref) => ({ state: 'current', at: ref }),
    href: (ref) => `/prs/${DIFF_MOCK_PR}?ref=${formatCodeRef(ref)}`,
    codeScreenHref: () => undefined,
    eager: false,
    open: async (ref) => {
      opened.push(ref)
      return { state: 'current', at: ref }
    },
  }
  return { opened, resolver }
}

function mount(initial: WorkspaceSearch = { tab: 'explain' }) {
  const { opened, resolver } = recorder()
  const searches: WorkspaceSearch[] = []
  let current = initial
  function Harness() {
    const [search, setSearch] = useState<WorkspaceSearch>(initial)
    return (
      <CodeRefResolverContext.Provider value={resolver}>
        <div className="ws-pane-centre">
          <section data-path={SAVE_SITE.path}>
            <table>
              <tbody>
                <tr className="light-diff-line added">
                  <td className="ln" />
                  <td className="ln">{SAVE_SITE.line}</td>
                  <td className="code" data-testid="diff-line">
                    require(org)
                  </td>
                </tr>
              </tbody>
            </table>
          </section>
        </div>
        <ExplainView
          pr={DIFF_MOCK_PR}
          search={search}
          onSearch={(next) => {
            searches.push(next)
            current = next
            setSearch(next)
          }}
          elk={elk}
        />
      </CodeRefResolverContext.Provider>
    )
  }
  const view = mountScreen(() => <Harness />)
  return { ...view, opened, searches, search: () => current }
}

const tree = () => screen.findByRole('region', { name: 'Call tree' })
const rowOf = async (label: string) => {
  const rows = within(await tree()).getAllByRole('listitem')
  return rows.find((r) => r.classList.contains('plan-tree-row') && r.textContent?.includes(label))!
}
const loaded = async () => {
  await screen.findByRole('list', { name: /Call tree of/ })
  await screen.findByRole('region', { name: 'Explanation' })
}

describe('the stories', () => {
  it('lists the plan’s stories with their severity counts, the untraced one marked', async () => {
    mount()
    const stories = await screen.findByRole('list', { name: 'Stories' })
    const items = within(stories).getAllByRole('listitem')
    expect(items.map((i) => i.dataset.story)).toEqual(['S1', 'S2', 'S3'])
    // S1's save holds the blocker of the first file
    await waitFor(() => expect(within(items[0]).getByLabelText(/1 blocker/)).toBeInTheDocument())
    expect(within(items[2]).getByText('not traced')).toBeInTheDocument()
    expect(within(items[0]).getByRole('button', { current: true })).toBeInTheDocument()
  })

  it('subtitles a story with the agent’s intent hint, marked as the agent’s', async () => {
    answer('GET', '/hints', [
      { id: 'h1', kind: 'INTENT', unit: 'U1', text: 'Orgs own experiments\nmore', state: 'new' },
    ])
    mount()
    const stories = await screen.findByRole('list', { name: 'Stories' })
    const intent = await within(stories).findByText(/Intent \(agent\): Orgs own experiments$/)
    const line = intent.closest('[data-origin="agent"]')!
    expect(
      within(line as HTMLElement).getByRole('img', { name: /Written by the agent/ }),
    ).toBeTruthy()
  })

  it('opens a story at its first stop, and the diff follows', async () => {
    const { search, opened } = mount()
    await loaded()
    const s2 = within(await screen.findByRole('list', { name: 'Stories' })).getAllByRole('button', {
      name: /Scheduled task/,
    })[0]
    fireEvent.click(s2)
    await waitFor(() => expect(search().story).toBe('S2'))
    expect(search().node).toBe(index(FLOW.archiver, PLAN_STORIES[1]))
    await waitFor(() => expect(opened.at(-1)?.symbol).toBe(FLOW.archiver))
  })
})

describe('the three-way sync', () => {
  it('a node chosen in the tree moves the diff to its lines and the map to the node', async () => {
    const { search, opened } = mount()
    await loaded()
    fireEvent.click((await rowOf('ExperimentService.save')).querySelector('.plan-tree-label')!)
    await waitFor(() => expect(search().node).toBe(index(FLOW.save)))
    expect(search()).toMatchObject({ tab: 'explain', story: 'S1' })
    // Through the one resolver, with the symbol's lines from the plan
    const ref = opened.at(-1)!
    expect(ref).toMatchObject({ symbol: FLOW.save, path: SAVE_SITE.path, side: 'HEAD' })
    expect(ref.lines!.start).toBeLessThanOrEqual(SAVE_SITE.line)
    await waitFor(() =>
      expect(
        document.querySelector(`.flow-node-selected[data-symbol="${CSS.escape(FLOW.save)}"]`),
      ).not.toBeNull(),
    )
    expect(await rowOf('ExperimentService.save')).toHaveAttribute('aria-current', 'step')
  })

  it('a node chosen on the map selects it in the tree and moves the diff', async () => {
    const { search, opened } = mount()
    await loaded()
    const node = await waitFor(() => {
      const el = document.querySelector<HTMLElement>(
        `.flow-node[data-symbol="${CSS.escape(FLOW.guard)}"] .flow-node-main`,
      )
      expect(el).not.toBeNull()
      return el!
    })
    fireEvent.click(node)
    await waitFor(() => expect(search().node).toBe(index(FLOW.guard)))
    await waitFor(() => expect(opened.at(-1)?.symbol).toBe(FLOW.guard))
  })

  it('a symbol whose lines no hunk shows opens on its file in the diff, never leaving the page', async () => {
    const { search, opened } = mount({ tab: 'explain', story: 'S1', node: index(FLOW.save) })
    await loaded()
    await waitFor(() => expect(opened.length).toBe(0))
    press('ArrowRight')
    await waitFor(() => expect(search().node).toBe(index(FLOW.guard)))
    // The plan puts the guard below save, past the file's hunks: its file's card, not the code screen
    await waitFor(() => expect(opened.at(-1)?.symbol).toBe(FLOW.guard))
    expect(opened.at(-1)).toMatchObject({ path: SAVE_SITE.path })
    expect(opened.at(-1)?.lines).toBeUndefined()
    // Save's own lines are in a hunk: they open as they are
    press('ArrowLeft')
    await waitFor(() => expect(opened.at(-1)?.symbol).toBe(FLOW.save))
    expect(opened.at(-1)?.lines).toBeDefined()
  })

  it('moving in the diff selects the enclosing symbol, without moving the diff', async () => {
    const { search, opened } = mount({ tab: 'explain', story: 'S1', node: 0 })
    await loaded()
    const before = opened.length
    fireEvent.click(screen.getByTestId('diff-line'))
    await waitFor(() => expect(search().node).toBe(index(FLOW.save)))
    expect(opened).toHaveLength(before)
  })

  it('reopens the story and the node the URL keeps', async () => {
    mount({ tab: 'explain', story: 'S1', node: index(FLOW.guard) })
    const step = await screen.findByRole('region', { name: 'Step' })
    expect(within(step).getByText('Step 3 of 3')).toBeInTheDocument()
    expect(within(step).getByTitle(FLOW.guard)).toBeInTheDocument()
  })
})

describe('the stepper', () => {
  it('steps with the arrows, changes story with up and down, opens with Enter and leaves with Escape', async () => {
    const { search, opened } = mount({ tab: 'explain', story: 'S1', node: 0 })
    await loaded()
    press('ArrowRight')
    await waitFor(() => expect(search().node).toBe(index(FLOW.save)))
    expect(opened.at(-1)?.symbol).toBe(FLOW.save)
    press('ArrowLeft')
    await waitFor(() => expect(search().node).toBe(0))
    press('ArrowDown')
    await waitFor(() => expect(search().story).toBe('S2'))
    press('ArrowUp')
    await waitFor(() => expect(search().story).toBe('S1'))
    const count = opened.length
    press('Enter')
    await waitFor(() => expect(opened).toHaveLength(count + 1))
    expect(opened.at(-1)?.symbol).toBe(S1.tree[search().node!].symbol)
    press('Escape')
    await waitFor(() => expect(search().tab).toBeUndefined())
    // Coming back finds the same place
    expect(search()).toMatchObject({ story: 'S1' })
  })

  it('steps past the end of a story into the next one, and shows where the tour is', async () => {
    const { search } = mount({ tab: 'explain', story: 'S1', node: index(FLOW.guard) })
    const step = await screen.findByRole('region', { name: 'Step' })
    const crumbs = within(step).getByRole('navigation', { name: 'Where the tour is' })
    expect(
      within(crumbs)
        .getAllByRole('button')
        .map((b) => b.textContent),
    ).toEqual(S1.tree.map((n) => n.label))
    // A crumb goes back up the path
    fireEvent.click(within(crumbs).getByRole('button', { name: 'saveExperiment' }))
    await waitFor(() => expect(search().node).toBe(0))
    fireEvent.click(within(step).getByRole('button', { name: /Next/ }))
    await waitFor(() => expect(search().node).toBe(index(FLOW.save)))
    press('ArrowRight')
    press('ArrowRight')
    await waitFor(() => expect(search().story).toBe('S2'))
  })

  it('ends the tour on the review’s conclusion at the last step of the last story', async () => {
    mount({ tab: 'explain', story: 'S1', node: 0 })
    await loaded()
    expect(screen.queryByRole('region', { name: "The review's conclusion" })).toBeNull()
    press('ArrowDown')
    press('ArrowDown')
    const end = await screen.findByRole('region', { name: "The review's conclusion" })
    expect(within(end).getByText(/End of the tour/)).toBeInTheDocument()
    expect(
      within(screen.getByRole('region', { name: 'Step' })).getByRole('button', { name: /Next/ }),
    ).toBeDisabled()
  })
})

describe('the step view', () => {
  it('shows the change at the step beside what the review says, findings, hints and graph notes', async () => {
    mount({ tab: 'explain', story: 'S1', node: index(FLOW.save) })
    const step = await screen.findByRole('region', { name: 'Step' })
    const change = await within(step).findByRole('table', { name: `Change in ${SAVE_SITE.path}` })
    expect(within(change).getAllByRole('row').length).toBeGreaterThan(0)
    const says = await within(step).findByRole('list', { name: 'Findings, hints and notes' })
    await waitFor(() =>
      expect(within(says).getByText('Missing org scope on experiment lookup')).toBeInTheDocument(),
    )
    expect(says.querySelector('[data-annotation^="hint:"]')).not.toBeNull()
  })

  it('lists a FIX hint and a graph note on a call into the step', async () => {
    const hint = (id: string, data: Annotation['data'], ref: ReturnType<typeof codeRef>) =>
      ({
        id,
        kind: data.kind,
        source: 'AGENT',
        targets: [{ ref, role: 'PRIMARY', resolved: { state: 'CURRENT', at: ref, inDiff: true } }],
        title: id === 'hint:fix' ? 'Fixes the tenant leak' : 'Only when the org is set',
        status: { state: 'new', tone: 'accent' },
        data,
        provenance: { commit: DIFF_MOCK_HEAD, at: '2026-12-11T09:00:00Z' },
        owner: { kind: data.kind, id },
      }) as Annotation
    const extra = [
      hint(
        'hint:fix',
        { kind: 'hint', hint: 'FIX' } as never,
        codeRef(DIFF_MOCK_HEAD, 'HEAD', {
          path: SAVE_SITE.path,
          lines: [SAVE_SITE.line, SAVE_SITE.line],
        }),
      ),
      hint(
        'graph-note:call',
        { kind: 'graph-note', note: 'CONDITION' } as never,
        codeRef(DIFF_MOCK_HEAD, 'HEAD', { symbol: FLOW.save, callee: FLOW.guard }),
      ),
    ]
    answer('GET', '/annotations', {
      pr: DIFF_MOCK_PR,
      head: DIFF_MOCK_HEAD,
      mergeBase: DIFF_MOCK_BASE,
      items: [...ANNOTATION_MOCK_ITEMS, ...extra],
      sources: [],
      cut: {},
    })
    mount({ tab: 'explain', story: 'S1', node: index(FLOW.save) })
    let step = await screen.findByRole('region', { name: 'Step' })
    const says = await within(step).findByRole('list', { name: 'Findings, hints and notes' })
    const row = (await within(says).findByText('Fixes the tenant leak')).closest('li')!
    expect(row.closest('ul')).toHaveAccessibleName('Findings, hints and notes')
    expect(within(row).getByText('Hint · FIX')).toBeInTheDocument()
    // The call note is on the guard's row in the tree, as a label on the call from save
    const guard = await rowOf('OrgGuard.require')
    expect(within(guard).getByText('Only when the org is set')).toBeInTheDocument()
    expect(
      within(guard).getAllByText(/^ExperimentService\.save\(.*\) calls it$/).length,
    ).toBeGreaterThan(0)
    press('ArrowRight')
    step = await screen.findByRole('region', { name: 'Step' })
    await waitFor(() =>
      expect(within(step).getByText('Only when the org is set')).toBeInTheDocument(),
    )
  })
})

describe('the explanation', () => {
  it('reads the stored explanation in place: the summary, notes on nodes and calls, and citations', async () => {
    mount({ tab: 'explain', story: 'S1', node: index(FLOW.save) })
    const panel = await screen.findByRole('region', { name: 'Explanation' })
    const summary = await within(panel).findByText(/reaches ExperimentService#save/)
    // Marked as the agent's
    expect(summary.closest('[data-origin="agent"]')).not.toBeNull()
    // Citations are code references, the dropped one says so
    expect(within(panel).getByRole('link', { name: /^Citation 1:/ })).toBeInTheDocument()
    expect(within(panel).getByRole('link', { name: /^Citation 2:/ })).toBeInTheDocument()
    expect(within(panel).getByText(/1 reference dropped/)).toBeInTheDocument()
    expect(within(panel).getByText(/1 note dropped by Skeptic/)).toBeInTheDocument()

    // Stage notes on the tree: on save itself, and on its call to the guard
    const save = await rowOf('ExperimentService.save')
    expect(within(save).getByText(/Now takes an OrgId/)).toBeInTheDocument()
    expect(within(save).getByText('(reference dropped)')).toBeInTheDocument()
    expect(within(save).getByText(/Stores the experiment only after/)).toBeInTheDocument()
    expect(within(save).getByText(/calls ExperimentDao\.save/)).toBeInTheDocument()
    const guard = await rowOf('OrgGuard.require')
    expect(
      within(guard).getByText(/Only reached once the caller’s org is known/),
    ).toBeInTheDocument()
    expect(within(guard).getByRole('link', { name: /^Citation 3:/ })).toBeInTheDocument()

    // And in the step view
    const step = screen.getByRole('region', { name: 'Step' })
    const notes = within(step).getByRole('list', { name: 'Stage notes' })
    expect(within(notes).getByText(/On its call to ExperimentDao\.save/)).toBeInTheDocument()
  })

  it('a citation opens through the resolver and selects its node', async () => {
    const { search, opened } = mount({ tab: 'explain', story: 'S1', node: 0 })
    const panel = await screen.findByRole('region', { name: 'Explanation' })
    fireEvent.click(await within(panel).findByRole('link', { name: /^Citation 1:/ }))
    await waitFor(() => expect(search().node).toBe(index(FLOW.guard)))
    // A symbol-only citation opens at the symbol's lines the plan knows
    expect(opened.at(-1)).toMatchObject({ symbol: FLOW.guard, path: SAVE_SITE.path })
  })

  it('says it is out of date and which way, dimmed, with Regenerate', async () => {
    mount()
    const stale = await screen.findByRole('note', { name: 'Out of date' })
    expect(stale).toHaveTextContent('OVERLAY_CHANGED')
    expect(stale).not.toHaveTextContent('HEAD_CHANGED')
    expect(screen.getByRole('button', { name: 'Regenerate' })).toBeEnabled()
    expect(document.querySelector('.explain-summary')).toHaveAttribute('data-stale', 'true')
  })

  it('says a new push made it out of date', async () => {
    answer('GET', '/explain', { ...EXPLAIN_MOCK, outOfDate: ['HEAD_CHANGED'] })
    mount()
    const stale = await screen.findByRole('note', { name: 'Out of date' })
    expect(stale).toHaveTextContent('HEAD_CHANGED')
    expect(stale).toHaveTextContent('The PR has new commits')
  })

  it('a current explanation is not dimmed and says nothing of being out of date', async () => {
    answer('GET', '/explain', { ...EXPLAIN_MOCK, outOfDate: [] })
    mount()
    await screen.findByText(/reaches ExperimentService#save/)
    expect(screen.queryByRole('note', { name: 'Out of date' })).toBeNull()
    expect(document.querySelector('.explain-summary')).not.toHaveAttribute('data-stale')
  })

  it('runs only on a click, after the cap is confirmed, and says how it runs', async () => {
    answer(
      'GET',
      '/explain',
      { title: 'Not Found', status: 404, code: 'EXPLANATION_NOT_FOUND' },
      404,
    )
    const spy = vi.spyOn(apiClient, 'POST')
    const posts = () =>
      (spy.mock.calls as unknown[][]).filter(([path]) => path === '/api/prs/{n}/explain').length
    mount()
    const panel = await screen.findByRole('region', { name: 'Explanation' })
    expect(await within(panel).findByText(/Not explained yet/)).toHaveTextContent('$5.00')
    const ask = within(panel).getByRole('button', { name: 'Explain this PR' })
    // Asking first: Cancel sends nothing
    fireEvent.click(ask)
    let dialog = await screen.findByRole('dialog', { name: 'Explain this PR?' })
    expect(dialog).toHaveTextContent(
      `It may spend up to $5.00${MOCK_META.explainModel ? ` on ${MOCK_META.explainModel}` : ''} at medium effort`,
    )
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }))
    await act(async () => {})
    expect(posts()).toBe(0)
    fireEvent.click(ask)
    dialog = await screen.findByRole('dialog', { name: 'Explain this PR?' })
    fireEvent.click(within(dialog).getByRole('button', { name: 'Explain, up to $5.00' }))
    await waitFor(() => expect(posts()).toBe(1))
    const status = await within(panel).findByRole('status')
    expect(status).toHaveTextContent('Waiting for its turn in the queue')
    expect(within(panel).queryByRole('button', { name: /Explain this PR|Regenerate/ })).toBeNull()
  })

  it('shows what the server says when it refuses, such as an exhausted cap', async () => {
    answer(
      'POST',
      '/explain',
      {
        title: 'Conflict',
        status: 409,
        detail: 'Nothing remains under the cost cap of PR 18340',
        code: 'BUDGET_EXHAUSTED',
      },
      409,
    )
    mount()
    fireEvent.click(await screen.findByRole('button', { name: 'Regenerate' }))
    const dialog = await screen.findByRole('dialog', { name: 'Regenerate the explanation?' })
    fireEvent.click(within(dialog).getByRole('button', { name: /Explain, up to/ }))
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Nothing remains under the cost cap of PR 18340',
    )
  })

  it('keeps the agent’s text as text: markup stays visible and inert', async () => {
    mount({ tab: 'explain', story: 'S2' })
    const panel = await screen.findByRole('region', { name: 'Explanation' })
    await within(panel).findByText(HOSTILE_SUMMARY.slice(0, 20), { exact: false })
    expect(panel).toHaveTextContent('<img src=x onerror=')
    expectInert(document.body)
    expect((window as unknown as Record<string, unknown>)[HOSTILE_EXPLAIN_MARK.split('.')[1]]).toBe(
      undefined,
    )
  })
})

describe('without a plan', () => {
  it('says why there is nothing to explain', async () => {
    answer('GET', '/units', { title: 'Not Found', status: 404, code: 'PLAN_NOT_FOUND' }, 404)
    mount()
    expect(await screen.findByText('Nothing to explain yet')).toBeInTheDocument()
  })

  it('says a plan without stories has none', async () => {
    answer('GET', '/units', { ...PLAN_MOCK, stories: [] })
    mount()
    expect(await screen.findByText('No stories')).toBeInTheDocument()
  })
})
