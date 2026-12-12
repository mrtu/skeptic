// Graph notes and stage notes on the time lines (REF-5): rows by kind in the PR's Activity, interleaved by time, and in
// a finding's Timeline under the run that left them, each with who wrote it and a link to where it is
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { describe, expect, it } from 'vitest'
import { B1_KEY, REVIEW_1, REVIEW_3 } from '../../mocks/activity'
import { HOSTILE_TITLE } from '../../mocks/annotations'
import { TooltipProvider } from '../../ui'
import { annotationKeys, type Annotation, type AnnotationPage } from '../annotations'
import { annotation, linesTarget, symbolTarget, TEST_HEAD } from '../annotations/testing'
import type { ActivityItem } from './api'
import { ActivityPanel } from './ActivityPanel'
import { mergeActivity, notesOfFinding, timelineNotes } from './notes'
import { useHistoryServer, WithFindings } from './test-utils'
import { Timeline } from './Timeline'

const PR = 18287
useHistoryServer()

const at = (note: Annotation, time: string, job?: string): Annotation => ({
  ...note,
  provenance: { ...note.provenance, at: time, ...(job ? { job } : {}) },
})

const NEWEST = at(
  annotation({
    kind: 'graph-note',
    id: 'g1',
    targets: [symbolTarget('io.x.Dao#save()', { path: 'mod/src/Dao.java', start: 4, end: 9 })],
    title: 'When `org` is null the save is refused',
  }),
  '2026-12-11T10:50:00Z',
  REVIEW_3,
)
const BETWEEN = at(
  annotation({
    kind: 'stage-note',
    id: 's1',
    targets: [symbolTarget('io.x.Service#save()')],
    title: HOSTILE_TITLE,
    outOfDate: 'OVERLAY_CHANGED',
  }),
  '2026-12-10T09:00:00Z',
  REVIEW_1,
)
const USERS = at(
  annotation({
    kind: 'graph-note',
    id: 'u1',
    source: 'USER',
    targets: [symbolTarget('io.x.Dao#load()')],
    title: 'Checked again by the caller',
  }),
  '2026-12-01T09:00:00Z',
)
const SIGNAL = annotation({ kind: 'signal', id: 'p', targets: [linesTarget('a.java', 'HEAD', 3)] })

const page = (items: Annotation[]): AnnotationPage => ({
  pr: PR,
  head: TEST_HEAD,
  mergeBase: 'b'.repeat(40),
  items,
  sources: [],
  cut: {},
})

/** The page as the workspace holds it, which the time lines read without asking again. */
function hold(client: QueryClient, items: Annotation[]) {
  client.setQueryData(annotationKeys.page(PR, TEST_HEAD), { page: page(items) })
}

function client() {
  return new QueryClient({ defaultOptions: { queries: { retry: false } } })
}

describe('timelineNotes and mergeActivity', () => {
  const item = (time: string): ActivityItem => ({ type: 'REVIEW_RUN', at: time })

  it('keeps graph and stage notes only, newest first', () => {
    expect(timelineNotes(page([USERS, SIGNAL, BETWEEN, NEWEST])).map((n) => n.id)).toEqual([
      'graph-note:g1',
      'stage-note:s1',
      'graph-note:u1',
    ])
    expect(timelineNotes(undefined)).toEqual([])
  })

  it('interleaves notes with the activity by time', () => {
    const rows = mergeActivity(
      [item('2026-12-11T10:00:00Z'), item('2026-12-05T10:00:00Z')],
      timelineNotes(page([USERS, BETWEEN, NEWEST])),
      true,
    )
    expect(rows.map((r) => (r.type === 'note' ? r.note.id : r.item.at))).toEqual([
      'graph-note:g1',
      '2026-12-11T10:00:00Z',
      'stage-note:s1',
      '2026-12-05T10:00:00Z',
      'graph-note:u1',
    ])
  })

  it('holds back notes older than the oldest item while older activity is still to load', () => {
    const rows = mergeActivity(
      [item('2026-12-11T10:00:00Z'), item('2026-12-05T10:00:00Z')],
      timelineNotes(page([USERS, BETWEEN, NEWEST])),
      false,
    )
    expect(
      rows.filter((r) => r.type === 'note').map((r) => r.type === 'note' && r.note.id),
    ).toEqual(['graph-note:g1', 'stage-note:s1'])
    // With no activity at all, every note shows
    expect(mergeActivity([], [NEWEST], true)).toHaveLength(1)
  })
})

describe('notesOfFinding', () => {
  const flowStep = annotation({
    kind: 'flow-step',
    id: `${B1_KEY}:1`,
    targets: [symbolTarget('io.x.Service#save()')],
  })
  const own = { ...flowStep, owner: { kind: 'finding', id: B1_KEY } }
  const anchor = {
    ...annotation({
      kind: 'finding',
      id: B1_KEY,
      targets: [linesTarget('mod/src/Dao.java', 'HEAD', 8)],
    }),
    owner: { kind: 'finding', id: B1_KEY },
  }

  it("takes the run's notes on the finding's flow symbols and on lines that meet its anchors", () => {
    const p = page([own, anchor, NEWEST, BETWEEN, USERS])
    expect(notesOfFinding(p, B1_KEY, new Set([REVIEW_1])).map((n) => n.id)).toEqual([
      'stage-note:s1',
    ])
    expect(notesOfFinding(p, B1_KEY, new Set([REVIEW_3])).map((n) => n.id)).toEqual([
      'graph-note:g1',
    ])
    // The user's note has no run, and another finding's flow is not this one's
    expect(notesOfFinding(p, B1_KEY, new Set(['other']))).toEqual([])
    expect(notesOfFinding(p, 'another', new Set([REVIEW_1, REVIEW_3]))).toEqual([])
  })
})

function openActivity(c: QueryClient) {
  return render(
    <QueryClientProvider client={c}>
      <TooltipProvider>
        <WithFindings pr={PR}>
          {(findings) => <ActivityPanel pr={PR} findings={findings} />}
        </WithFindings>
      </TooltipProvider>
    </QueryClientProvider>,
  )
}

describe('the Activity tab with notes', () => {
  it('lists graph and stage notes by kind among the events, each with its mark and link, as text', async () => {
    const c = client()
    hold(c, [NEWEST, BETWEEN, USERS, SIGNAL])
    openActivity(c)
    const list = await screen.findByRole('list', { name: 'Activity' })
    const rows = [...list.querySelectorAll<HTMLElement>(':scope > li')]
    // The newest note leads the time line, the signal is no time line row
    expect(rows[0]).toHaveAttribute('data-annotation', 'graph-note:g1')
    expect(rows.filter((r) => r.dataset.annotation).map((r) => r.dataset.kind)).toEqual([
      'graph-note',
      'stage-note',
      'graph-note',
    ])
    const first = rows[0]!
    expect(within(first).getByText('Graph note · Condition')).toBeTruthy()
    expect(within(first).getByText('When `org` is null the save is refused')).toBeTruthy()
    expect(within(first).getByRole('img', { name: /Written by the agent/ })).toBeTruthy()
    expect(within(first).getByRole('link', { name: /^Graph note: / }).textContent).toContain(
      'on Dao.save()',
    )
    expect(within(first).getByRole('link', { name: /Open job/ })).toBeTruthy()
    // The stage note: dimmed, written before the overlay changed, its hostile title text only
    const stage = rows.find((r) => r.dataset.kind === 'stage-note')!
    expect(stage.querySelector('.hist-annotation-dimmed')).not.toBeNull()
    expect(within(stage).getByText('overlay changed')).toBeTruthy()
    expect(stage.textContent).toContain('<img src=x onerror=')
    expect(stage.querySelector('img')).toBeNull()
    // The user's own note carries the person
    const user = rows.find((r) => r.dataset.annotation === 'graph-note:u1')!
    expect(within(user).getByRole('img', { name: 'Written by you' })).toBeTruthy()
  })

  it('leaves notes out while a filter is set, like the review runs', async () => {
    const c = client()
    hold(c, [NEWEST])
    openActivity(c)
    await screen.findByRole('list', { name: 'Activity' })
    fireEvent.click(screen.getByRole('button', { name: 'You' }))
    await waitFor(() =>
      expect(document.querySelector('[data-annotation="graph-note:g1"]')).toBeNull(),
    )
    expect(
      screen.getByText('Review runs and notes are listed only when nothing is filtered.'),
    ).toBeTruthy()
  })

  it('follows the page when it is fetched again, with no request of its own', async () => {
    const c = client()
    openActivity(c)
    await screen.findByRole('list', { name: 'Activity' })
    expect(document.querySelector('[data-annotation]')).toBeNull()
    act(() => hold(c, [NEWEST]))
    await waitFor(() =>
      expect(document.querySelector('[data-annotation="graph-note:g1"]')).not.toBeNull(),
    )
  })
})

describe('a finding’s Timeline with notes', () => {
  it('shows the notes a run left on the finding’s flow under that run', async () => {
    const c = client()
    const flowStep = {
      ...annotation({
        kind: 'flow-step',
        id: `${B1_KEY}:1`,
        targets: [symbolTarget('io.x.Service#save()')],
      }),
      owner: { kind: 'finding', id: B1_KEY },
    }
    hold(c, [flowStep, BETWEEN, NEWEST])
    render(
      <QueryClientProvider client={c}>
        <TooltipProvider>
          <Timeline pr={PR} findingKey={B1_KEY} />
        </TooltipProvider>
      </QueryClientProvider>,
    )
    const list = await screen.findByRole('list', { name: 'Timeline' })
    const group = list.querySelector<HTMLElement>(`:scope > li[data-job="${REVIEW_1}"]`)!
    const note = group.querySelector<HTMLElement>('[data-annotation="stage-note:s1"]')!
    expect(note).not.toBeNull()
    expect(within(note).getByText(/^Stage note 1/)).toBeTruthy()
    expect(within(note).getByLabelText(/^Stage note: /)).toBeTruthy()
    // A note of another run on code this finding does not pass through is not in its history
    expect(list.querySelector('[data-annotation="graph-note:g1"]')).toBeNull()
  })
})
