// The PR's Activity tab (THR-7, THR §4.3) on the history mocks: every finding's events and the review runs on one
// time line, the filters by actor and operation, paging, a row that opens its finding, and `6` that shows the tab
import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import { useState } from 'react'
import { describe, expect, it } from 'vitest'
import { DRAFT_KEY, MOCK_PR_EVENTS } from '../../mocks/activity'
import { THREAD_FINDING_KEY } from '../../mocks/findings'
import { Tabs, TooltipProvider } from '../../ui'
import { validateWorkspaceSearch } from '../workspace/search'
import { ACTOR_KINDS } from './api'
import { ActivityPanel, useActivityTab } from './ActivityPanel'
import { renderWithClient, useHistoryServer, WithFindings } from './test-utils'

const PR = 18287
const { reads } = useHistoryServer()

function openActivity(limit?: number) {
  return renderWithClient(
    <TooltipProvider>
      <WithFindings pr={PR}>
        {(findings) => <ActivityPanel pr={PR} findings={findings} {...(limit ? { limit } : {})} />}
      </WithFindings>
    </TooltipProvider>,
  )
}

const activity = () => screen.findByRole('list', { name: 'Activity' })
const rows = (list: HTMLElement) => [...list.querySelectorAll<HTMLElement>(':scope > li')]
const lastRead = () => reads[reads.length - 1]

describe('the Activity tab', () => {
  it('lists every finding’s events and the review runs on one time line, newest first', async () => {
    openActivity()
    const list = await activity()
    const items = rows(list)
    const runs = items.filter((r) => r.hasAttribute('data-run'))
    expect(runs).toHaveLength(4)
    expect(items).toHaveLength(MOCK_PR_EVENTS.length + 4)
    // Newest first: the ask's proposal of 10:43 leads
    expect(items[0]).toHaveAttribute('data-event-id', '01JF5Q7A00000000000000EV06')
    // Every actor kind shows, each with its mark
    expect(new Set(items.map((r) => r.dataset.actor).filter(Boolean))).toEqual(new Set(ACTOR_KINDS))
    const unattributed = items.find((r) => r.dataset.actor === 'UNATTRIBUTED')!
    expect(within(unattributed).getByRole('img', { name: /nobody is recorded/ })).toBeTruthy()
    const exported = items.find((r) => r.dataset.actor === 'EXPORT_JOB')!
    expect(within(exported).getByRole('link', { name: /Open job 01JDE0EXP0RT/ })).toHaveAttribute(
      'href',
      '/jobs/01JDE0EXP0RT00000000000001',
    )
    // A review run: the agent's mark, its kind as a link to the job, its verdict and findings
    const run = runs[0]
    expect(within(run).getByRole('img', { name: /Written by the agent/ })).toBeTruthy()
    expect(within(run).getByRole('link', { name: /Open job 01JE0REV1EW/ })).toHaveTextContent(
      'Re-review',
    )
    expect(run).toHaveTextContent('Changes requested')
    // A log entry no job wrote, its day the start of the day: the oldest run
    expect(runs[3]).toHaveTextContent('Human pass')
    expect(within(runs[3]).getByRole('img', { name: 'Review file log' })).toBeTruthy()
    // Each event names its finding
    expect(within(items[0]).getByRole('button', { name: '18287-W3' })).toBeTruthy()
  })

  it('filters by who acted and by what happened, which leaves the runs out', async () => {
    openActivity()
    let list = await activity()
    fireEvent.click(screen.getByRole('button', { name: 'You', pressed: false }))
    await waitFor(() => expect(lastRead()).toContain('actor=USER'))
    await waitFor(async () => {
      list = await activity()
      expect(rows(list).every((r) => r.dataset.actor === 'USER')).toBe(true)
    })
    expect(rows(list)).toHaveLength(MOCK_PR_EVENTS.filter((e) => e.actor.kind === 'USER').length)
    expect(
      screen.getByText('Review runs and notes are listed only when nothing is filtered.'),
    ).toBeTruthy()
    // Two actors: the parameter is repeated
    fireEvent.click(screen.getByRole('button', { name: 'Skeptic', pressed: false }))
    await waitFor(() => expect(lastRead()).toMatch(/actor=USER&actor=SYSTEM/))
    // An operation as well
    fireEvent.click(screen.getByText('What', { selector: 'summary' }))
    fireEvent.click(screen.getByRole('checkbox', { name: 'Message posted' }))
    await waitFor(() => expect(lastRead()).toContain('operation=MESSAGE_POSTED'))
    await waitFor(async () => {
      list = await activity()
      expect(rows(list).map((r) => r.dataset.operation)).toEqual([
        'MESSAGE_POSTED',
        'MESSAGE_POSTED',
        'MESSAGE_POSTED',
      ])
    })
    // Cleared: everything again, the runs too
    fireEvent.click(screen.getByRole('button', { name: 'Clear filters' }))
    await waitFor(async () => {
      list = await activity()
      expect(rows(list)).toHaveLength(MOCK_PR_EVENTS.length + 4)
    })
    expect(lastRead()).not.toContain('actor=')
  })

  it('says when nothing matches the filters', async () => {
    openActivity()
    await activity()
    fireEvent.click(screen.getByText('What', { selector: 'summary' }))
    fireEvent.click(screen.getByRole('checkbox', { name: 'Review file restored' }))
    fireEvent.click(screen.getByRole('button', { name: 'Carry forwards', pressed: false }))
    expect(await screen.findByText('No activity')).toBeTruthy()
    expect(screen.getByText(/Nothing matches these filters/)).toBeTruthy()
  })

  it('pages with the app’s cursor', async () => {
    openActivity(10)
    const list = await activity()
    expect(rows(list)).toHaveLength(10)
    fireEvent.click(screen.getByRole('button', { name: 'Load older' }))
    await waitFor(async () => expect(rows(await activity())).toHaveLength(20))
    expect(lastRead()).toMatch(/before=[^&]+/)
    // No item twice
    const ids = rows(await activity()).map((r) => r.dataset.eventId ?? r.textContent)
    expect(new Set(ids).size).toBe(ids.length)
  })

  it('opens a row’s finding on its timeline, and goes back', async () => {
    openActivity()
    const list = await activity()
    fireEvent.click(within(rows(list)[0]).getByRole('button', { name: '18287-W3' }))
    const detail = await screen.findByRole('region', { name: 'Finding 18287-W3' })
    expect(within(detail).getByRole('tab', { name: /Timeline/ })).toHaveAttribute(
      'aria-selected',
      'true',
    )
    expect(await within(detail).findByRole('list', { name: 'Timeline' })).toBeTruthy()
    fireEvent.click(within(detail).getByRole('button', { name: 'Activity' }))
    expect(await activity()).toBeTruthy()
    // Escape goes back too
    fireEvent.click(within(rows(await activity())[0]).getByRole('button', { name: '18287-W3' }))
    await screen.findByRole('region', { name: 'Finding 18287-W3' })
    fireEvent.keyDown(document.body, { key: 'Escape' })
    expect(await activity()).toBeTruthy()
  })

  it('keeps a discarded draft’s history readable, read-only', async () => {
    openActivity()
    const list = await activity()
    const discarded = rows(list).find((r) => r.dataset.operation === 'DRAFT_DISCARDED')!
    fireEvent.click(within(discarded).getByRole('button', { name: 'Unused import' }))
    const gone = await screen.findByRole('region', { name: 'A finding no longer listed' })
    expect(gone).toHaveTextContent('Its history stays, read-only')
    const timeline = await within(gone).findByRole('list', { name: 'Timeline' })
    expect(timeline.querySelectorAll('li[data-event-id]')).toHaveLength(2)
    expect(within(timeline).queryByRole('button', { name: 'Revert to here' })).toBeNull()
    expect(reads.some((r) => r.includes(`/api/findings/${DRAFT_KEY}/events`))).toBe(true)
  })
})

describe('the Activity tab in the workspace', () => {
  function Workspace() {
    const [tab, setTab] = useState('findings')
    const activityTab = useActivityTab({
      pr: PR,
      findings: [],
      scope: 'PR workspace',
      onShow: () => setTab('activity'),
    })
    return (
      <Tabs
        label="Review pane"
        tabs={[{ id: 'findings', label: 'Findings', content: <p>Findings</p> }, activityTab]}
        selected={tab}
        onSelect={setTab}
      />
    )
  }

  it('opens with 6', async () => {
    renderWithClient(
      <TooltipProvider>
        <Workspace />
      </TooltipProvider>,
    )
    expect(screen.getByRole('tab', { name: 'Activity' })).toHaveAttribute('aria-selected', 'false')
    fireEvent.keyDown(document.body, { key: '6' })
    await waitFor(() =>
      expect(screen.getByRole('tab', { name: 'Activity' })).toHaveAttribute(
        'aria-selected',
        'true',
      ),
    )
    expect(await activity()).toBeTruthy()
  })

  it('is a tab the URL keeps', () => {
    expect(validateWorkspaceSearch({ tab: 'activity' })).toEqual({ tab: 'activity' })
    expect(validateWorkspaceSearch({ tab: THREAD_FINDING_KEY })).toEqual({})
  })
})
