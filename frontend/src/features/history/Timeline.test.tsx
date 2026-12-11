// A finding's timeline (THR-7) on the history mocks: newest first, grouped by job, each actor's mark, the change
// as a field diff, the backfilled note, links, paging and the rollback cross-links
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { describe, expect, it, vi } from 'vitest'
import { B1_CREATED, B1_KEY, B1_ROLLBACK, MOCK_PR_EVENTS, W1_KEY } from '../../mocks/activity'
import { liveFinding, THREAD_FINDING_KEY } from '../../mocks/findings'
import { TooltipProvider } from '../../ui'
import type { FindingEvent } from './api'
import { editDeltas, OPERATION_LABELS, snapshotDiff } from './describe'
import { EventBody } from './Event'
import { useHistoryServer } from './test-utils'
import { Timeline } from './Timeline'

const PR = 18287
const { reads } = useHistoryServer()

function renderTimeline(key: string, props: Partial<Parameters<typeof Timeline>[0]> = {}) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  return render(
    <QueryClientProvider client={client}>
      <TooltipProvider>
        <Timeline pr={PR} findingKey={key} {...props} />
      </TooltipProvider>
    </QueryClientProvider>,
  )
}

const timeline = () => screen.findByRole('list', { name: 'Timeline' })
const groupsOf = (list: HTMLElement) => [...list.querySelectorAll<HTMLElement>(':scope > li')]
const eventRows = (root: ParentNode) => [...root.querySelectorAll<HTMLElement>('li[data-event-id]')]

describe('the timeline', () => {
  it('lists the events newest first, grouped by job, each actor with its mark', async () => {
    renderTimeline(THREAD_FINDING_KEY)
    const list = await timeline()
    const ids = eventRows(list).map((r) => r.dataset.eventId)
    const expected = MOCK_PR_EVENTS.filter((e) => e.finding === THREAD_FINDING_KEY)
      .sort((a, b) => (a.at === b.at ? (a.id < b.id ? 1 : -1) : a.at < b.at ? 1 : -1))
      .map((e) => e.id)
    expect(ids).toEqual(expected)
    // The ask's message and proposal share a group, the user's message is its own, the re-review's three are one
    const groups = groupsOf(list)
    expect(groups.map((g) => [g.dataset.actor, eventRows(g).length])).toEqual([
      ['ASK_JOB', 2],
      ['USER', 1],
      ['REVIEW_JOB', 3],
      ['REVIEW_JOB', 1],
      ['REVIEW_JOB', 1],
    ])
    // The agent's jobs carry the Skeptic mark, the user the person
    expect(within(groups[0]).getAllByRole('img', { name: /Written by the agent/ })[0]).toBeTruthy()
    expect(within(groups[1]).getByRole('img', { name: 'Done by you' })).toBeTruthy()
    // The job as a link to its page
    expect(within(groups[2]).getByRole('link', { name: /Open job 01JE0REV1EW/ })).toHaveAttribute(
      'href',
      '/jobs/01JE0REV1EW000000000000001',
    )
    // The head as a SHA
    expect(within(groups[0]).getAllByLabelText(/^Commit a3b7947/)[0]).toBeInTheDocument()
  })

  it('marks Skeptic with a gear and an unattributed change with a warning', async () => {
    renderTimeline(B1_KEY)
    const list = await timeline()
    const unattributed = list.querySelector<HTMLElement>('li[data-actor="UNATTRIBUTED"]')!
    expect(
      within(unattributed).getByRole('img', { name: /nobody is recorded as having made it/ }),
    ).toBeTruthy()
    expect(unattributed).toHaveTextContent('no recorded operation made this change')
    const exportGroup = list.querySelector<HTMLElement>('li[data-actor="EXPORT_JOB"]')!
    expect(within(exportGroup).getByRole('img', { name: /Skeptic, exporting edits/ })).toBeTruthy()
    expect(exportGroup.querySelector('.hist-mark-system')).not.toBeNull()
  })

  it('says a backfilled event is from records before history was kept', async () => {
    renderTimeline(W1_KEY)
    const list = await timeline()
    const created = eventRows(list).find((r) => r.dataset.operation === 'CREATED')!
    expect(created).toHaveTextContent('From records before history was kept')
    const system = created.closest<HTMLElement>('li[data-actor]')!
    expect(within(system).getByRole('img', { name: 'Skeptic itself' })).toBeTruthy()
    // Every other event says nothing of the kind
    expect(list.querySelectorAll('.hist-backfilled')).toHaveLength(1)
  })

  it('shows a merge as a word diff of the title', async () => {
    renderTimeline(THREAD_FINDING_KEY)
    const list = await timeline()
    const merged = list.querySelector<HTMLElement>(
      'li[data-event-id="01JF5Q7A00000000000000EV03"]',
    )!
    const title = merged.querySelector<HTMLElement>('[data-field="title"]')!
    expect(title).toHaveTextContent('Title')
    expect([...title.querySelectorAll('ins')].map((n) => n.textContent)).toEqual([
      'added: org ',
      'added:  on save',
    ])
    // A move: the anchor before and after, with what the re-review did to it
    const moved = list.querySelector<HTMLElement>('li[data-operation="REANCHORED"]')!
    expect(moved.querySelector('[data-field="anchor"] del')).toHaveTextContent(
      'ExperimentService.java:198-200 at 9f8e7d6',
    )
    expect(moved.querySelector('[data-field="anchor"] ins')).toHaveTextContent(
      ':204-206 at a3b7947 (moved)',
    )
    // Each side is a code reference (REF-2): outside a workspace it opens the code screen at its own commit
    expect(moved.querySelector('[data-field="anchor"] del a')).toHaveAttribute(
      'href',
      '/code/9f8e7d6c5b4a39281706f5e4d3c2b1a098765432/polymon/experiments/ExperimentService.java#L198',
    )
    expect(moved.querySelector('[data-field="anchor"] ins a')).toHaveAttribute(
      'href',
      expect.stringMatching(
        /^\/code\/a3b7947[0-9a-f]{33}\/polymon\/experiments\/ExperimentService\.java#L204$/,
      ),
    )
    expect(moved).toHaveTextContent('moved from line 198 to 204')
    // A status change says it in words
    const fixed = list.querySelector<HTMLElement>('li[data-event-id="01JF5Q7A00000000000000EV1F"]')!
    const status = fixed.querySelector('[data-field="status"]')!
    expect(status.querySelector('del')).toHaveTextContent('was: Open')
    expect(status.querySelector('ins')).toHaveTextContent('Fixed')
  })

  it('renders every operation of the mock history in words with its field diff', () => {
    const client = new QueryClient()
    for (const event of MOCK_PR_EVENTS) {
      const { container, unmount } = render(
        <QueryClientProvider client={client}>
          <TooltipProvider>
            <EventBody event={event} />
          </TooltipProvider>
        </QueryClientProvider>,
      )
      expect(container.querySelector('.hist-op')).toHaveTextContent(
        OPERATION_LABELS[event.operation],
      )
      const fields = [...container.querySelectorAll<HTMLElement>('[data-field]')].map(
        (f) => f.dataset.field,
      )
      // The snapshots' changes, or, on an edit event whose snapshots are equal, what its edit does
      const stored = snapshotDiff(event.before, event.after).map((d) => d.field)
      const edited =
        stored.length === 0 && event.edit
          ? editDeltas(event.edit, event.before).map((d) => d.field)
          : []
      expect(fields).toEqual([...stored, ...edited])
      unmount()
    }
    // And the mock history has them all
    expect(new Set(MOCK_PR_EVENTS.map((e) => e.operation))).toEqual(
      new Set(Object.keys(OPERATION_LABELS)),
    )
  })

  it('links the message and the edit an event came with', async () => {
    const onShowMessage = vi.fn()
    const onShowEdit = vi.fn()
    renderTimeline(THREAD_FINDING_KEY, { onShowMessage, onShowEdit })
    const list = await timeline()
    const proposal = list.querySelector<HTMLElement>('li[data-operation="PROPOSAL_MADE"]')!
    fireEvent.click(within(proposal).getByRole('button', { name: 'the message' }))
    expect(onShowMessage).toHaveBeenCalledWith('01JF5Q7A000000000000000MS2')
    fireEvent.click(within(proposal).getByRole('button', { name: 'the edit' }))
    expect(onShowEdit).toHaveBeenCalledWith('01JF5Q7A000000000000000ED1')
  })

  it('pages older events with Load older', async () => {
    renderTimeline(THREAD_FINDING_KEY, { limit: 3 })
    const list = await timeline()
    expect(eventRows(list)).toHaveLength(3)
    fireEvent.click(screen.getByRole('button', { name: 'Load older' }))
    await waitFor(() =>
      expect(eventRows(screen.getByRole('list', { name: 'Timeline' }))).toHaveLength(6),
    )
    fireEvent.click(screen.getByRole('button', { name: 'Load older' }))
    await waitFor(() =>
      expect(eventRows(screen.getByRole('list', { name: 'Timeline' }))).toHaveLength(8),
    )
    // A page shorter than the limit is the last
    await waitFor(() => expect(screen.queryByRole('button', { name: /Load older/ })).toBeNull())
    const pages = [...new Set(reads.filter((r) => r.includes(THREAD_FINDING_KEY)))]
    expect(pages[0]).toContain('limit=3')
    expect(pages[1]).toContain('before=')
    // Each page asks for the events older than the last one shown
    const shown = eventRows(screen.getByRole('list', { name: 'Timeline' })).map(
      (r) => r.dataset.eventId,
    )
    expect(pages[1]).toContain(`before=${shown[2]}`)
    expect(pages[2]).toContain(`before=${shown[5]}`)
  })

  it("shows a reverted event's rollback and goes to it, and the rollback goes back", async () => {
    renderTimeline(B1_KEY)
    const list = await timeline()
    const created = list.querySelector<HTMLElement>(`li[data-event-id="${B1_CREATED}"]`)!
    expect(created).toHaveTextContent('The finding was reverted to this state')
    const rollback = list.querySelector<HTMLElement>(`li[data-event-id="${B1_ROLLBACK}"]`)!
    rollback.scrollIntoView = vi.fn()
    fireEvent.click(within(created).getByRole('button', { name: 'See the rollback' }))
    expect(document.activeElement).toBe(rollback)
    expect(rollback).toHaveClass('hist-flash')
    expect(rollback).toHaveTextContent('Rollback requested')
    expect(rollback).toHaveTextContent('Reverts the finding to an earlier event')
    created.scrollIntoView = vi.fn()
    fireEvent.click(within(rollback).getByRole('button', { name: 'an earlier event' }))
    expect(document.activeElement).toBe(created)
  })

  it('offers Revert to here only on events that changed state, and only with the finding', async () => {
    const { unmount } = renderTimeline(THREAD_FINDING_KEY)
    let list = await timeline()
    expect(within(list).queryAllByRole('button', { name: 'Revert to here' })).toHaveLength(0)
    unmount()
    const finding = liveFinding(THREAD_FINDING_KEY)!
    renderTimeline(THREAD_FINDING_KEY, { finding })
    list = await timeline()
    const offered = eventRows(list)
      .filter((r) => within(r).queryByRole('button', { name: 'Revert to here' }))
      .map((r) => r.dataset.eventId)
    const revertible = MOCK_PR_EVENTS.filter(
      (e: FindingEvent) => e.finding === THREAD_FINDING_KEY && e.revertible,
    ).map((e) => e.id)
    expect(new Set(offered)).toEqual(new Set(revertible))
    expect(offered).not.toContain('01JF5Q7A00000000000000EV06')
  })

  it('says what an edit did on real data, where the snapshots are equal (T7-2)', async () => {
    const { unmount } = renderTimeline(W1_KEY)
    let list = await timeline()
    const severity = list.querySelector<HTMLElement>(
      'li[data-event-id="01JF5Q7A0000000000000W1E05"]',
    )!
    expect(severity).toHaveTextContent('Edit made')
    expect(severity).toHaveTextContent('Severity to NIT')
    const field = severity.querySelector<HTMLElement>('[data-field="severity"]')!
    expect(field.querySelector('del')).toHaveTextContent('Warning')
    expect(field.querySelector('ins')).toHaveTextContent('Nit')
    unmount()

    renderTimeline(B1_KEY)
    list = await timeline()
    const voided = list.querySelector<HTMLElement>(
      'li[data-event-id="01JF5Q7A0000000000000B1E02"]',
    )!
    expect(voided).toHaveTextContent('Voided - Parameterised further down')
    expect(voided.querySelector('[data-field="status"] ins')).toHaveTextContent('Voided')
    const undone = list.querySelector<HTMLElement>(
      'li[data-event-id="01JF5Q7A0000000000000B1E04"]',
    )!
    expect(undone).toHaveTextContent('Undone: Voided - Parameterised in QueryRunner')
    const rollback = list.querySelector<HTMLElement>(`li[data-event-id="${B1_ROLLBACK}"]`)!
    expect(rollback).toHaveTextContent('(rollback)')
    expect(rollback.querySelector('[data-field="status"] ins')).toHaveTextContent('Open')
  })
})
