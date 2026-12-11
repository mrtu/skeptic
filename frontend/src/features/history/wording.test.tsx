// The rollback dialog says what Confirm will do (wave THR review, T7-5): an empty plan that only approximations
// explain is no "nothing to revert", an undo-only plan undoes and is reported as undone, and a reopen lists only the
// fields it changes
import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { describe, expect, it } from 'vitest'
import { THREAD_FINDING_KEY } from '../../mocks/findings'
import { TooltipProvider } from '../../ui'
import type { RollbackPlan } from './api'
import { confirmLabel } from './RollbackDialog'
import { rollbackDoneText, Timeline } from './Timeline'
import { renderWithClient, useHistoryServer, WithFindings } from './test-utils'

const PR = 18287
const SHA = 'a'.repeat(64)
const { server, mock } = useHistoryServer()

/** The finding's timeline, with the app's preview and apply answered by `plan`. */
async function revertWith(plan: Omit<RollbackPlan, 'to' | 'planSha256'>) {
  const applies: unknown[] = []
  server.use(
    http.post('/api/findings/:key/rollback', async ({ request }) => {
      const body = (await request.json()) as { preview?: boolean }
      const target = mock().events.find((e) => e.finding === THREAD_FINDING_KEY && e.revertible)!
      if (body.preview) return HttpResponse.json({ ...plan, to: target.id, planSha256: SHA })
      applies.push(body)
      return HttpResponse.json({ event: '01JF5Q7A00000000000000EVZZ', edits: [] }, { status: 201 })
    }),
  )
  renderWithClient(
    <TooltipProvider>
      <WithFindings pr={PR}>
        {(findings) => (
          <Timeline
            pr={PR}
            findingKey={THREAD_FINDING_KEY}
            finding={findings.find((f) => f.key === THREAD_FINDING_KEY)}
          />
        )}
      </WithFindings>
    </TooltipProvider>,
  )
  const list = await screen.findByRole('list', { name: 'Timeline' })
  fireEvent.click(within(list).getAllByRole('button', { name: 'Revert to here' })[0])
  const dialog = await screen.findByRole('dialog', { name: /to an earlier state\?/ })
  await within(dialog).findByRole('region', { name: 'Inverse edits' })
  return { dialog, applies }
}

describe('the rollback dialog in words', () => {
  it('says no edit can do it when the plan is empty for want of a way, not "nothing to revert"', async () => {
    const { dialog } = await revertWith({
      edits: [],
      approximations: ['Skeptic kept no copy of the finding’s text, so it cannot be reopened'],
    })
    expect(dialog).toHaveTextContent('No edit can take the finding back to that state')
    expect(dialog).not.toHaveTextContent('Nothing to revert')
  })

  it('still says nothing to revert when the finding is as the event left it', async () => {
    const { dialog } = await revertWith({ edits: [], approximations: [] })
    expect(dialog).toHaveTextContent('Nothing to revert: the finding is as that event left it.')
  })

  it('confirms an undo-only plan as an undo, and reports it as undone', async () => {
    const { dialog, applies } = await revertWith({
      edits: [{ action: 'UNDO', kind: 'severity', edit: '01JF5Q7A000000000000000ED9' }],
      approximations: [],
    })
    fireEvent.click(within(dialog).getByRole('button', { name: 'Undo 1 pending edit' }))
    await waitFor(() => expect(applies).toHaveLength(1))
    expect(await screen.findByRole('status')).toHaveTextContent(
      'Rollback requested: 1 pending edit undone.',
    )
    expect(screen.queryByText(/0 pending edits added/)).toBeNull()
  })

  it('lists only the fields a reopen changes', async () => {
    const { dialog } = await revertWith({
      edits: [
        {
          action: 'CREATE',
          kind: 'reopen',
          payload: {
            title: 'Missing org scope on save',
            what: 'Saves without the org.',
            reason: 'Reverted',
            reopenAs: 'SAME_ID',
          },
        },
      ],
      approximations: [],
    })
    const fields = within(dialog).getByRole('group', { name: 'Fields it puts back' })
    expect(
      [...fields.querySelectorAll<HTMLElement>('[data-field]')].map((f) => f.dataset.field),
    ).toEqual(['what'])
  })
})

describe('what Confirm and the note say', () => {
  const step = (action: 'CREATE' | 'UNDO') => ({ action, kind: 'severity' as const })
  it('names adds and undos', () => {
    expect(confirmLabel({ edits: [step('CREATE')] })).toBe('Add 1 pending edit')
    expect(confirmLabel({ edits: [step('CREATE'), step('CREATE')] })).toBe('Add 2 pending edits')
    expect(confirmLabel({ edits: [step('UNDO'), step('UNDO')] })).toBe('Undo 2 pending edits')
    expect(confirmLabel({ edits: [step('CREATE'), step('UNDO')] })).toBe(
      'Add 1 pending edit and undo 1',
    )
    expect(rollbackDoneText(2, 0)).toBe('2 pending edits added')
    expect(rollbackDoneText(0, 1)).toBe('1 pending edit undone')
    expect(rollbackDoneText(1, 2)).toBe('1 pending edit added and 2 undone')
  })
})
