// "Revert to here" (THR-7, THR §5.1) on the history mocks: the preview with each inverse edit as a field diff, the
// approximations and what is not reverted, Confirm with the plan's hash, the plan that moved, and the edits pending
// with origin rollback in the pending bar. Every mutation carries the session token
import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import { useState } from 'react'
import { describe, expect, it } from 'vitest'
import { FIXED_EVENT, S1_CREATED } from '../../mocks/activity'
import { liveFinding, STALE_FINDING_KEY, THREAD_FINDING_KEY } from '../../mocks/findings'
import { TooltipProvider } from '../../ui'
import { PendingEditsBar } from '../edits'
import type { Finding, FindingEvent } from './api'
import { RollbackDialog } from './RollbackDialog'
import { FindingDetail } from '../thread'
import { renderWithClient, useHistoryServer, WithFindings } from './test-utils'

const PR = 18287
const CREATED = '01JF5Q7A00000000000000EV01'
const { mock } = useHistoryServer()

function open(key = THREAD_FINDING_KEY) {
  return renderWithClient(
    <TooltipProvider>
      <WithFindings pr={PR}>
        {(findings) => {
          const finding = findings.find((f) => f.key === key)
          return (
            <>
              <PendingEditsBar pr={PR} findings={findings} />
              {finding && (
                <FindingDetail
                  pr={PR}
                  finding={finding}
                  onBack={() => {}}
                  initialTab="timeline"
                  pollMs={10}
                />
              )}
            </>
          )
        }}
      </WithFindings>
    </TooltipProvider>,
  )
}

async function revert(eventId: string) {
  const list = await screen.findByRole('list', { name: 'Timeline' })
  const row = list.querySelector<HTMLElement>(`li[data-event-id="${eventId}"]`)!
  fireEvent.click(within(row).getByRole('button', { name: 'Revert to here' }))
  const dialog = await screen.findByRole('dialog', { name: /to an earlier state\?/ })
  await within(dialog).findByRole('region', { name: 'Inverse edits' })
  return dialog
}

const rollbacks = () => mock().requests

describe('Revert to here', () => {
  it('previews the inverse edits as field diffs, with the approximation and what is not reverted', async () => {
    open()
    const dialog = await revert(FIXED_EVENT)
    expect(dialog).toHaveAccessibleName('Revert 18287-W3 to an earlier state?')
    // Asked as a preview, with the session token, changing nothing
    expect(rollbacks()).toHaveLength(1)
    expect(rollbacks()[0].body).toEqual({ to: FIXED_EVENT, preview: true })
    expect(rollbacks()[0].token).toMatch(/^mock-session-token-/)
    expect(liveFinding(THREAD_FINDING_KEY)!.pendingEdits).toEqual([])
    // The target in words
    expect(dialog).toHaveTextContent('Back to the state after Changed by a review')
    // Each inverse edit: the title put back as a word diff, the void with its reason
    const steps = within(dialog).getByRole('region', { name: 'Inverse edits' })
    const items = [...steps.querySelectorAll<HTMLElement>('.hist-step')]
    expect(items.map((i) => `${i.dataset.action} ${i.dataset.kind}`)).toEqual([
      'CREATE text',
      'CREATE void',
    ])
    const title = items[0].querySelector<HTMLElement>('[data-field="title"]')!
    expect([...title.querySelectorAll('del')].map((d) => d.textContent)).toEqual([
      'removed: org ',
      'removed:  on save',
    ])
    expect(items[1]).toHaveTextContent('Void the finding')
    expect(items[1]).toHaveTextContent('Reason Reverted to its state of 2026-12-10: Fixed')
    // The approximation in words, and what stays
    expect(within(dialog).getByRole('region', { name: 'Approximations' })).toHaveTextContent(
      'The finding was Fixed then. A human pass can only void a finding',
    )
    const stays = within(dialog).getByRole('region', { name: 'Not reverted' })
    expect(stays).toHaveTextContent('the events since remain')
    expect(stays).toHaveTextContent('its log entry, its verdict, its summary and other findings')
    expect(stays).toHaveTextContent('Thread messages and proposals')
    expect(within(dialog).getByRole('button', { name: 'Add 2 pending edits' })).toBeEnabled()
  })

  it('confirms with the plan’s hash: the edits wait in the pending bar with origin rollback', async () => {
    open()
    const bar = await screen.findByRole('region', { name: 'Pending edits' })
    await waitFor(() => expect(bar).toHaveTextContent('No pending edits'))
    const dialog = await revert(CREATED)
    fireEvent.click(within(dialog).getByRole('button', { name: 'Add 1 pending edit' }))
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    const apply = rollbacks()[1]
    expect(apply.body).toEqual({ to: CREATED, planSha256: expect.stringMatching(/^[0-9a-f]{64}$/) })
    expect(apply.token).toMatch(/^mock-session-token-/)
    // The edits, origin rollback, pending
    const pending = liveFinding(THREAD_FINDING_KEY)!.pendingEdits
    expect(pending.map((e) => [e.kind, e.origin, e.state])).toEqual([
      ['text', 'ROLLBACK', 'PENDING'],
    ])
    expect(pending[0].payload).toEqual({ title: 'Missing scope' })
    // Said where the rollback was asked, and in the pending bar with its origin
    expect(await screen.findByText(/Rollback requested: 1 pending edit added/)).toBeInTheDocument()
    expect(screen.getByRole('list', { name: 'Edits the rollback added' })).toHaveTextContent(
      'Title or text edited rollback',
    )
    await waitFor(() => expect(bar).toHaveTextContent('1 pending edit on 1 finding'))
    expect(bar).toHaveTextContent('1 rollback')
    // The history is appended to, never rewritten: the rollback is the newest event and names its target
    const list = await screen.findByRole('list', { name: 'Timeline' })
    await waitFor(() =>
      expect(list.querySelector('li[data-event-id]')).toHaveAttribute(
        'data-operation',
        'ROLLBACK_REQUESTED',
      ),
    )
    expect(list.querySelector(`li[data-event-id="${CREATED}"]`)).toHaveTextContent(
      'The finding was reverted to this state',
    )
    expect(list.querySelectorAll('li[data-event-id]')).toHaveLength(9)
  })

  it('shows the new plan when the finding changed since the preview, and confirms that one', async () => {
    open(STALE_FINDING_KEY)
    const dialog = await revert(S1_CREATED)
    const steps = () =>
      [...dialog.querySelectorAll<HTMLElement>('.hist-step')].map((i) => i.dataset.kind)
    expect(steps()).toEqual(['text'])
    const first = await within(dialog).findByRole('button', { name: 'Add 1 pending edit' })
    fireEvent.click(first)
    // Refused: the new plan, said so, and nothing created
    expect(await within(dialog).findByRole('alert')).toHaveTextContent(
      'The finding changed since the preview. This is the new plan',
    )
    await waitFor(() => expect(steps()).toEqual(['severity', 'text']))
    expect(dialog.querySelector('[data-kind="severity"]')).toHaveTextContent('Nit to Suggestion')
    expect(liveFinding(STALE_FINDING_KEY)!.pendingEdits).toEqual([])
    const refused = rollbacks()[1]
    // Confirm again sends the new plan's hash
    fireEvent.click(within(dialog).getByRole('button', { name: 'Add 2 pending edits' }))
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    const again = rollbacks()[2]
    expect(again.body).not.toEqual(refused.body)
    expect(liveFinding(STALE_FINDING_KEY)!.pendingEdits.map((e) => [e.kind, e.origin])).toEqual([
      ['severity', 'ROLLBACK'],
      ['text', 'ROLLBACK'],
    ])
  })

  it('cancels without asking for anything but the preview', async () => {
    open()
    const dialog = await revert(CREATED)
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }))
    await waitFor(() => expect(screen.queryByRole('dialog')).toBeNull())
    expect(rollbacks().map((r) => r.body)).toEqual([{ to: CREATED, preview: true }])
    expect(liveFinding(THREAD_FINDING_KEY)!.pendingEdits).toEqual([])
  })
})

describe('the rollback dialog belongs to one finding (T7-1)', () => {
  it("never confirms one finding's plan on another: a finding handed in plans again", async () => {
    const event: FindingEvent = mock().events.find((e) => e.id === CREATED)!
    function Dialogs() {
      const [which, setWhich] = useState(THREAD_FINDING_KEY)
      return (
        <WithFindings pr={PR}>
          {(all: Finding[]) => {
            const finding = all.find((f) => f.key === which)
            return finding ? (
              <RollbackDialog
                pr={PR}
                finding={finding}
                target={event}
                onClose={() => setWhich(STALE_FINDING_KEY)}
                onApplied={() => {}}
              />
            ) : null
          }}
        </WithFindings>
      )
    }
    renderWithClient(<Dialogs />)
    const dialog = await screen.findByRole('dialog')
    await within(dialog).findByRole('button', { name: 'Add 1 pending edit' })

    // Back, or `n`, hands the open dialog another finding (here through its Cancel, which the test wires to it)
    fireEvent.click(within(dialog).getByRole('button', { name: 'Cancel' }))
    await waitFor(() =>
      expect(rollbacks().map((r) => r.path)).toContain(
        `/api/findings/${STALE_FINDING_KEY}/rollback`,
      ),
    )
    const confirm = within(screen.getByRole('dialog')).getAllByRole('button').at(-1)!
    fireEvent.click(confirm)
    // Nothing applied anywhere with the first finding's plan
    expect(rollbacks().filter((r) => (r.body as { planSha256?: string }).planSha256)).toEqual([])
    expect(rollbacks()[1]).toMatchObject({
      path: `/api/findings/${STALE_FINDING_KEY}/rollback`,
      body: { to: CREATED, preview: true },
    })
  })

  it("never shows one finding's rollback on the next one's timeline", async () => {
    function Detail() {
      const [which, setWhich] = useState(THREAD_FINDING_KEY)
      return (
        <TooltipProvider>
          <button type="button" onClick={() => setWhich(STALE_FINDING_KEY)}>
            Next finding
          </button>
          <WithFindings pr={PR}>
            {(all: Finding[]) => {
              const finding = all.find((f) => f.key === which)
              return finding ? (
                <FindingDetail pr={PR} finding={finding} onBack={() => {}} initialTab="timeline" />
              ) : null
            }}
          </WithFindings>
        </TooltipProvider>
      )
    }
    renderWithClient(<Detail />)
    const dialog = await revert(CREATED)
    fireEvent.click(within(dialog).getByRole('button', { name: 'Add 1 pending edit' }))
    expect(await screen.findByText(/Rollback requested: 1 pending edit added/)).toBeInTheDocument()

    fireEvent.click(screen.getByRole('button', { name: 'Next finding' }))
    await waitFor(() =>
      expect(document.querySelector('.thr-detail')).toHaveAttribute(
        'data-finding-key',
        STALE_FINDING_KEY,
      ),
    )
    expect(screen.queryByText(/Rollback requested: 1 pending edit added/)).toBeNull()
  })
})
