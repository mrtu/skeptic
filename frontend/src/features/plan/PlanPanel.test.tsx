// The Plan panel on the app's mocks (src/mocks/plan.ts with the workspace mock PR), as the app will send them:
// units in risk order, finding badges by anchor, bundles whose incomplete answers never read as "none", the
// no-plan and behind states, hints that jump to their anchor, and hostile text that stays text
import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import type { components } from '../../api/schema'
import { DIFF_MOCK_HEAD, DIFF_MOCK_PR, diffMockFindings } from '../../mocks/diff'
import { FLOW } from '../../mocks/flow'
import { handlers } from '../../mocks/handlers'
import { HOSTILE_PLAN_MARK, noPlan, PLAN_MOCK, planHandlers } from '../../mocks/plan'
import { expectInert, HOSTILE, mountScreen } from '../jobs/test-utils'
import {
  CodeRefResolverContext,
  formatCodeRef,
  type CodeRef,
  type CodeRefResolver,
  type OpenOptions,
} from '../refs'
import { PlanPanel, type PlanFocus } from './PlanPanel'

type Hint = components['schemas']['Hint']
type Job = components['schemas']['Job']

const server = setupServer(...planHandlers, ...handlers)
beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
afterEach(() => server.resetHandlers())
afterAll(() => server.close())

/** A resolver that records what each reference asks to open (REF-2). */
function recorder() {
  const opened: { ref: CodeRef; options?: OpenOptions }[] = []
  const resolver: CodeRefResolver = {
    resolve: (ref) => ({ state: 'current', at: ref }),
    lookup: async (ref) => ({ state: 'current', at: ref }),
    href: (ref) => `/prs/${DIFF_MOCK_PR}?ref=${formatCodeRef(ref)}`,
    codeScreenHref: () => undefined,
    eager: false,
    open: async (ref, options) => {
      opened.push({ ref, ...(options && Object.keys(options).length ? { options } : {}) })
      return { state: 'current', at: ref }
    },
  }
  return { opened, resolver }
}

function mount(focus: PlanFocus = {}) {
  const { opened, resolver } = recorder()
  const onFocus = vi.fn()
  const view = mountScreen(() => (
    <CodeRefResolverContext.Provider value={resolver}>
      <PlanPanel pr={DIFF_MOCK_PR} focus={focus} onFocus={onFocus} />
    </CodeRefResolverContext.Provider>
  ))
  return { ...view, opened, onFocus }
}

const panel = () => screen.getByRole('region', { name: 'Plan' })
const unitList = async () => screen.findByRole('list', { name: 'Review units' })
const unitItem = (position: number) =>
  document.querySelector<HTMLElement>(`.plan-unit[data-unit="U${position}"]`)!
const expand = (position: number) =>
  fireEvent.click(within(unitItem(position)).getByRole('button', { expanded: false }))

const hintsWith = (hints: Hint[]) =>
  server.use(
    http.get('/api/prs/:n/hints', ({ params }) =>
      Number(params.n) === DIFF_MOCK_PR ? HttpResponse.json(hints) : undefined,
    ),
  )
const anchor = (i: number) => diffMockFindings[i].anchors[0]

describe('PlanPanel', () => {
  it('lists the units by position with title, risk, symbols, paths and signal chips', async () => {
    mount()
    const list = await unitList()
    const titles = [...list.querySelectorAll('.plan-unit-title')].map((t) => t.textContent)
    expect(titles).toEqual(PLAN_MOCK.units.map((u) => u.title))
    expect([...list.querySelectorAll('.plan-unit-pos')].map((p) => p.textContent)).toEqual([
      '1',
      '2',
      '3',
      '4',
      '5',
    ])
    expect(within(unitItem(1)).getByLabelText('Risk 9.4')).toBeTruthy()
    expect(unitItem(1).querySelector('.plan-unit-where')?.textContent).toContain(
      'ExperimentService.save',
    )
    expect(unitItem(1).querySelector('.plan-unit-where')?.textContent).toContain(
      'Experiment00Service.java',
    )
    expect(within(unitItem(1)).getByText('Tenant scope')).toBeTruthy()
    expect(within(unitItem(1)).getByText('High fan in')).toBeTruthy()
    // The count in the header
    expect(within(panel()).getByRole('button', { name: /Plan\s*5/ })).toBeTruthy()
  })

  it('keeps the plan order whatever order the units arrive in', async () => {
    server.use(
      http.get('/api/prs/:n/units', () =>
        HttpResponse.json({ ...PLAN_MOCK, units: [...PLAN_MOCK.units].reverse() }),
      ),
    )
    mount()
    const list = await unitList()
    expect([...list.querySelectorAll('.plan-unit-pos')].map((p) => p.textContent)).toEqual([
      '1',
      '2',
      '3',
      '4',
      '5',
    ])
  })

  it('badges each unit with the open findings whose primary anchor it holds', async () => {
    mount()
    await unitList()
    await waitFor(() =>
      expect(within(unitItem(1)).getByRole('img', { name: '1 blocker' })).toBeTruthy(),
    )
    // The pre-existing suggestion in the same file sits outside the unit's lines, so it is not the unit's
    expect(within(unitItem(1)).queryByRole('img', { name: /suggestion/ })).toBeNull()
    expect(within(unitItem(2)).getByRole('img', { name: '1 warning' })).toBeTruthy()
    // A merge-base anchor in a removed symbol, and a head anchor in the second file
    expect(within(unitItem(3)).getByRole('img', { name: '1 warning, 1 suggestion' })).toBeTruthy()
    expect(within(unitItem(4)).queryByRole('img')).toBeNull()
    // A unit that knows no lines in its file takes the file's findings
    expect(within(unitItem(5)).getByRole('img', { name: '1 nit' })).toBeTruthy()
  })

  it('expands a unit to its signals, each placed by a link into the diff', async () => {
    const { opened, onFocus } = mount()
    await unitList()
    expand(1)
    expect(onFocus).toHaveBeenCalledWith({ unit: 'U1' }, false)
    const signals = within(unitItem(1)).getByRole('list', { name: 'Signals of unit 1' })
    expect(within(signals).getByText(/DAO access without an org id/)).toBeTruthy()
    expect(within(signals).getByText('3.0')).toBeTruthy()
    const line = anchor(0).lines.start
    fireEvent.click(
      within(signals).getByRole('link', { name: `Signal: Experiment00Service.java:${line}` }),
    )
    expect(opened).toEqual([
      {
        ref: {
          commit: DIFF_MOCK_HEAD,
          side: 'HEAD',
          path: anchor(0).path,
          lines: { start: line, end: line },
        },
      },
    ])
  })

  it('summarises the bundle: change kinds, entry points reached, tests and cross-cutting', async () => {
    const { onFocus } = mount()
    await unitList()
    expand(1)
    const bundle = within(unitItem(1)).getByLabelText('Bundle')
    expect(within(bundle).getByText('body, signature')).toBeTruthy()
    expect(within(bundle).getByText('GraphQL mutation saveExperiment')).toBeTruthy()
    expect(within(bundle).getByText('POST /api/experiments/import')).toBeTruthy()
    expect(within(bundle).getByText('ExperimentServiceTest#savesPerOrg')).toBeTruthy()
    expect(within(bundle).getByText(/wraps every GraphQL field \(571 fetchers\)/)).toBeTruthy()
    // A symbol opens in the Flow view
    fireEvent.click(within(bundle).getByRole('button', { name: /ExperimentService\.save/ }))
    expect(onFocus).toHaveBeenLastCalledWith(
      { unit: 'U1', symbol: FLOW.save, trace: FLOW.save },
      true,
    )
  })

  it('never shows a cut, unrecorded or unsearched answer as none', async () => {
    mount()
    await unitList()
    expand(2)
    const two = unitItem(2)
    const tests = within(two).getByText('Tests').nextElementSibling as HTMLElement
    expect(tests.textContent).toBe('unknown, not recorded by the index')
    expect(tests.querySelector('[data-coverage="NOT_RECORDED"]')).not.toBeNull()
    const callers = within(two).getByText('Callers').nextElementSibling as HTMLElement
    expect(callers.textContent).toBe('50+, cut at a limit')
    expect(within(two).getByText('Cut to fit: callers: 50 of 212 listed')).toBeTruthy()

    expand(3)
    const three = unitItem(3)
    // Complete and empty is "none", an entry-point search whose index was not ready is not
    expect((within(three).getByText('Tests').nextElementSibling as HTMLElement).textContent).toBe(
      'none',
    )
    expect(
      (within(three).getByText('Entry points').nextElementSibling as HTMLElement).textContent,
    ).toMatch(/^1, index not ready/)
  })

  it('says when a unit has no symbols because the index was not ready', async () => {
    mount()
    await unitList()
    expect(within(unitItem(4)).getByText('Symbols unavailable')).toBeTruthy()
    expand(4)
    const note = within(unitItem(4)).getByRole('note')
    expect(note.textContent).toMatch(/an index side was not ready/)
    expect(note.textContent).toContain('Experiment03Service.java')
    // Nothing traced, so no list claims anything
    expect(within(unitItem(4)).queryByText('Tests')).toBeNull()
    expect(within(unitItem(4)).queryByText('none')).toBeNull()
  })

  it('shows the PR-wide signals and the pending decisions', async () => {
    mount()
    await unitList()
    const prWide = screen.getByRole('list', { name: 'PR-wide signals' })
    expect(within(prWide).getByText('New dependency: com.example:retry 2.1')).toBeTruthy()
    expect(within(prWide).getByText('A TODO without a ticket')).toBeTruthy()
    expect(screen.getByText(/Keep W2 as a warning/)).toBeTruthy()
  })

  it('lists the hints by kind with their unit, and jumps to the anchor', async () => {
    hintsWith([
      {
        id: 'h1',
        kind: 'RISK',
        unit: 'U1',
        text: 'Check the **cache** key',
        state: 'new',
        anchor: anchor(0),
      },
      { id: 'h2', kind: 'TEST_GAP', unit: 'U3', text: 'Nothing tests the archiver', state: 'new' },
      { id: 'h3', kind: 'INTENT', text: 'Orgs own experiments', state: 'seen' },
    ])
    const { opened, onFocus } = mount()
    await unitList()
    const hints = await screen.findByRole('region', { name: 'Hints' })
    const groups = [...hints.querySelectorAll('.plan-hint-kind')].map((h) =>
      h.firstChild?.textContent?.trim(),
    )
    expect(groups).toEqual(['Intent', 'Risk', 'Test gap'])
    // Markdown, sanitised
    expect(within(hints).getByText('cache').tagName).toBe('STRONG')
    fireEvent.click(
      within(hints).getByRole('link', {
        name: `Hint: Experiment00Service.java:${anchor(0).lines.start}`,
      }),
    )
    expect(opened).toEqual([
      {
        ref: {
          commit: anchor(0).commit,
          side: anchor(0).side,
          path: anchor(0).path,
          lines: anchor(0).lines,
        },
        options: { zone: 'hint:h1' },
      },
    ])
    expect(within(hints).getAllByText('no anchor')).toHaveLength(2)
    // The unit chip opens the unit
    fireEvent.click(within(hints).getByRole('button', { name: 'U3' }))
    expect(onFocus).toHaveBeenLastCalledWith({ unit: 'U3' }, false)
    expect(within(unitItem(3)).getByRole('button', { expanded: true })).toBeTruthy()
  })

  it('says analysis has not run, with the latest analyse job', async () => {
    const job: Job = {
      id: '01JEX0ANALYSE0000000000AN1',
      type: 'ANALYSE',
      pr: DIFF_MOCK_PR,
      head: DIFF_MOCK_HEAD,
      status: 'FAILED',
      attempt: 1,
      createdAt: '2026-12-11T09:00:00Z',
      finishedAt: '2026-12-11T09:01:00Z',
      error: 'INDEX_NOT_READY: the head is still indexing',
    }
    server.use(
      http.get('/api/prs/:n/units', ({ params }) => noPlan(Number(params.n))),
      http.get('/api/jobs', () => HttpResponse.json([job])),
    )
    mount()
    expect(await screen.findByText('Analysis has not run')).toBeTruthy()
    expect(await screen.findByText('Failed')).toBeTruthy()
    expect(screen.getByText('INDEX_NOT_READY: the head is still indexing')).toBeTruthy()
    expect(screen.getByRole('link', { name: 'View' }).getAttribute('href')).toBe(`/jobs/${job.id}`)
    expect(screen.queryByRole('list', { name: 'Review units' })).toBeNull()
  })

  it('says when there is no analyse job yet', async () => {
    server.use(
      http.get('/api/prs/:n/units', ({ params }) => noPlan(Number(params.n))),
      http.get('/api/jobs', () => HttpResponse.json([])),
    )
    mount()
    expect(await screen.findByText(/No analyse job yet/)).toBeTruthy()
  })

  it('flags a plan made for an older head as behind, and still shows it', async () => {
    const older = 'aaaa000000000000000000000000000000018340'
    server.use(
      http.get('/api/prs/:n/units', () => HttpResponse.json({ ...PLAN_MOCK, head: older })),
    )
    mount()
    await unitList()
    const behind = screen.getByText(/This plan is for an older head/).closest('.plan-behind')!
    expect(behind.textContent).toContain(older.slice(0, 7))
    expect(behind.textContent).toMatch(/Analysis has not run for the latest head yet/)
  })

  it('renders hostile signal, title and hint text inert', async () => {
    server.use(
      http.get('/api/prs/:n/units', () =>
        HttpResponse.json({
          ...PLAN_MOCK,
          units: PLAN_MOCK.units.map((u, i) => (i === 0 ? { ...u, title: HOSTILE } : u)),
          pendingDecisions: [HOSTILE],
        }),
      ),
    )
    hintsWith([
      {
        id: 'h1',
        kind: 'RISK',
        unit: 'U2',
        text: `${HOSTILE} <iframe src="https://evil.example"></iframe>`,
        state: 'new',
      },
    ])
    const { container } = mount()
    await unitList()
    expand(1)
    expand(2)
    await screen.findByRole('region', { name: 'Hints' })
    expect(
      within(unitItem(2)).getByText(/Catch-all handler swallows <img src=x onerror=/),
    ).toBeTruthy()
    expect(unitItem(1).querySelector('.plan-unit-title')?.textContent).toContain('<script>')
    expectInert(container)
    expect(
      (window as unknown as Record<string, unknown>)[HOSTILE_PLAN_MARK.split('.')[1]],
    ).toBeUndefined()
  })

  it('collapses to its header', async () => {
    mount()
    await unitList()
    fireEvent.click(within(panel()).getByRole('button', { name: /Plan/, expanded: true }))
    expect(screen.queryByRole('list', { name: 'Review units' })).toBeNull()
  })
})

describe('the stories view', () => {
  it('lists the stories by entry point, each opening to its call tree', async () => {
    hintsWith([
      {
        id: 'h1',
        kind: 'INTENT',
        unit: 'U1',
        text: 'Experiments are saved per org\n\nmore',
        state: 'new',
      },
    ])
    const { onFocus } = mount({ unit: 'U3' })
    await unitList()
    fireEvent.click(screen.getByRole('button', { name: 'Stories' }))
    const stories = screen.getByRole('list', { name: 'Stories' })
    const titles = [...stories.querySelectorAll('.plan-unit-title')].map((t) => t.textContent)
    expect(titles).toEqual(PLAN_MOCK.stories!.map((s) => s.title))
    const s1 = stories.querySelector<HTMLElement>('[data-story="S1"]')!
    // The agent's intent as the subtitle, marked as the agent's
    expect(within(s1).getByText('Experiments are saved per org')).toBeTruthy()
    expect(within(s1).getByRole('img', { name: /agent/i })).toBeTruthy()
    // The story holding the focused unit is marked
    expect(stories.querySelector('[data-story="S2"]')?.hasAttribute('data-selected')).toBe(true)
    // Not traced, for the files on no path
    expect(
      within(stories.querySelector<HTMLElement>('[data-story="S3"]')!).getByText('not traced'),
    ).toBeTruthy()

    fireEvent.click(within(s1).getByRole('button', { expanded: false }))
    const tree = within(s1).getByRole('list', { name: /Call tree of/ })
    const rows = [...tree.querySelectorAll('.plan-tree-row')]
    expect(rows.map((r) => r.querySelector('.plan-tree-label')?.textContent)).toEqual([
      'saveExperiment',
      'CommonFetchers.sync',
      '2 calls',
      'ExperimentService.save',
      'OrgGuard.require',
    ])
    expect(rows.map((r) => r.getAttribute('style'))).toEqual([
      '--plan-depth: 0;',
      '--plan-depth: 1;',
      '--plan-depth: 2;',
      '--plan-depth: 3;',
      '--plan-depth: 4;',
    ])
    expect(within(tree).getByText('wraps 571')).toBeTruthy()
    // A by-name edge is dashed
    expect(rows[3].querySelector('.plan-tree-edge')?.getAttribute('data-edge')).toBe('dashed')
    fireEvent.click(
      within(tree).getByRole('button', {
        name: /^Show ExperimentService\.save.* in the Flow view$/,
      }),
    )
    expect(onFocus).toHaveBeenLastCalledWith(
      { unit: 'U1', symbol: FLOW.save, trace: FLOW.save },
      true,
    )
  })

  it("makes each story node a code reference to its symbol at the plan's head (REF-2)", async () => {
    const { opened } = mount({ unit: 'U2' })
    await unitList()
    fireEvent.click(screen.getByRole('button', { name: 'Stories' }))
    const s1 = screen
      .getByRole('list', { name: 'Stories' })
      .querySelector<HTMLElement>('[data-story="S1"]')!
    if (!within(s1).queryByRole('list', { name: /Call tree of/ })) {
      fireEvent.click(within(s1).getAllByRole('button')[0])
    }
    const tree = within(s1).getByRole('list', { name: /Call tree of/ })
    const node = within(tree).getByRole('link', {
      name: 'Called here, matched by name only: ExperimentService.save(Experiment, OrgId)',
    })
    expect(node.getAttribute('href')).toContain('?ref=skeptic:')
    fireEvent.click(node)
    expect(opened.at(-1)).toEqual({
      ref: { commit: PLAN_MOCK.head, side: 'HEAD', symbol: FLOW.save },
    })
  })

  it('takes a story unit back to the units view, opened', async () => {
    const { onFocus } = mount()
    await unitList()
    fireEvent.click(screen.getByRole('button', { name: 'Stories' }))
    const s2 = screen
      .getByRole('list', { name: 'Stories' })
      .querySelector<HTMLElement>('[data-story="S2"]')!
    fireEvent.click(within(s2).getByRole('button', { name: 'U3' }))
    expect(onFocus).toHaveBeenLastCalledWith({ unit: 'U3' }, false)
    await unitList()
    expect(within(unitItem(3)).getByRole('button', { expanded: true })).toBeTruthy()
  })

  it('renders hostile tree labels as text', async () => {
    const { container } = mount()
    await unitList()
    fireEvent.click(screen.getByRole('button', { name: 'Stories' }))
    const s2 = screen
      .getByRole('list', { name: 'Stories' })
      .querySelector<HTMLElement>('[data-story="S2"]')!
    fireEvent.click(within(s2).getByRole('button', { expanded: false }))
    expect(within(s2).getByText('<b>ExperimentArchiver</b>.archive')).toBeTruthy()
    expect(container.querySelector('.plan-tree b')).toBeNull()
  })
})
