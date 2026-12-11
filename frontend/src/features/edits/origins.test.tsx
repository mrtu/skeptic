// THR-6: pending edits say where they came from (yours, accepted from the agent, rollback), proposals still waiting
// are never counted as pending, and a reopen the linter refuses (REOPEN_NEEDS_NEW_ID) is added again as a new finding
import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { THREAD_FINDING_KEY } from '../../mocks/findings'
import { renderWithClient, useThreadServer, WithFindings } from '../thread/test-utils'
import type { Finding } from './api'
import { FindingActions } from './FindingActions'
import { pendingCount } from './pending'
import { PendingEditsBar } from './PendingEditsBar'
import { readdedAs } from './readd'

const PR = 18287
const { configure, mock } = useThreadServer()

function renderBar() {
  return renderWithClient(
    <WithFindings pr={PR}>
      {(findings) => (
        <>
          <PendingEditsBar pr={PR} findings={findings} pollMs={5} />
          <FindingActions pr={PR} finding={findings.find((f) => f.key === THREAD_FINDING_KEY)!} />
        </>
      )}
    </WithFindings>,
  )
}

const bar = () => screen.getByRole('region', { name: 'Pending edits' })

describe('pending edits and their origin', () => {
  it('never counts a proposal waiting, even one sent among the pending edits', () => {
    const finding = {
      key: 'k',
      pendingEdits: [
        { id: 'a', kind: 'severity', payload: {}, createdAt: '', state: 'PENDING' },
        { id: 'b', kind: 'text', payload: {}, createdAt: '', state: 'PROPOSED' },
      ],
      proposals: [{ id: 'c', kind: 'void', payload: {}, createdAt: '', state: 'PROPOSED' }],
    } as unknown as Finding
    expect(pendingCount([finding])).toBe(1)
  })

  it('the bar counts only pending edits: the thread finding’s proposal is not one', async () => {
    renderBar()
    expect(await screen.findByText('No pending edits')).toBeInTheDocument()
    expect(within(bar()).getByRole('button', { name: 'Export' })).toBeDisabled()
  })

  it('says which edits were accepted from the agent, in the bar and on the finding', async () => {
    configure({ pendingSeverity: true, reopen: true })
    renderBar()
    expect(await screen.findByText('2 pending edits on 1 finding')).toBeInTheDocument()
    expect(bar().querySelector('.pending-origins')).toHaveTextContent('1 accepted from the agent')
    const list = screen.getByRole('list', { name: 'Pending edits' })
    const items = within(list).getAllByRole('listitem')
    expect(items[0]).toHaveTextContent('Severity to SUGGESTION')
    expect(items[0].querySelector('[data-origin]')).toHaveTextContent('yours')
    expect(items[1]).toHaveTextContent('Reopened - The fix only covers one caller')
    expect(items[1].querySelector('[data-origin]')).toHaveTextContent('accepted from the agent')
    expect(within(items[1]).getByRole('img', { name: /Written by the agent/ })).toBeTruthy()
  })
})

describe('a reopen the linter refuses (REOPEN_NEEDS_NEW_ID)', () => {
  it('builds the new finding from the stored text, saying what it reopens', () => {
    const finding = {
      key: 'k',
      pr: PR,
      fileId: '18287-W3',
      severity: 'WARNING',
      title: 'Missing org scope on save',
      body: '- **Where:** `A.java:4`\n- **What:** `save` skips the org.\n- **Rule:** Security - tenancy',
      origin: 'FILE',
      status: 'FIXED',
      anchors: [
        {
          commit: 'c'.repeat(40),
          path: 'A.java',
          side: 'HEAD',
          lines: { start: 4, end: 4 },
          role: 'PRIMARY',
          derived: false,
        },
      ],
      flow: [],
      pendingEdits: [],
    } as unknown as Finding
    expect(readdedAs(finding)).toEqual({
      severity: 'WARNING',
      title: 'Missing org scope on save',
      where: '`A.java:4`',
      what: 'Reopens 18287-W3. `save` skips the org.',
      failure: 'As in 18287-W3',
      rule: 'Security - tenancy',
      introduced: 'INTRODUCED',
      anchor: { head: 'c'.repeat(40), path: 'A.java', side: 'HEAD', lines: { start: 4, end: 4 } },
    })
  })

  it('says why the export was refused and re-adds the finding as a new one, undoing the reopen', async () => {
    configure({ reopen: true })
    renderBar()
    await screen.findByText('1 pending edit on 1 finding')
    fireEvent.click(within(bar()).getByRole('button', { name: 'Export' }))
    expect(
      await within(bar()).findByText(/does not take a closed finding back with its id/),
    ).toBeInTheDocument()
    fireEvent.click(within(bar()).getByRole('button', { name: 'Re-add 18287-W3 as a new finding' }))
    await waitFor(() => expect(mock().state.requests.at(-1)?.path).toMatch(/\/undo$/))
    const [add, undo] = mock().state.requests.slice(-2)
    expect(add).toMatchObject({ method: 'POST', path: `/api/prs/${PR}/findings` })
    expect((add.body as { what: string }).what).toMatch(/^Reopens 18287-W3\. /)
    expect(undo.path).toBe('/api/edits/01JF5Q7A000000000000000ED8/undo')
    expect(add.token).toMatch(/^mock-session-token-/)
    expect(undo.token).toMatch(/^mock-session-token-/)
    // The refusal is answered: the new finding's add is what waits for the export now
    await waitFor(() =>
      expect(within(bar()).queryByText(/does not take a closed finding back/)).toBeNull(),
    )
    expect(await screen.findByText('1 pending edit on 1 finding')).toBeInTheDocument()
  })
})
