// A reopen proposal the linter cannot take under its id (wave THR review, T6-2): the accept answers
// REOPEN_NEEDS_NEW_ID, as the app's does, and the card offers "Re-add as a new finding", built from the stored text
// the proposal carries, never from the closed finding's body, which the app does not serve
import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { THREAD_FINDING_KEY } from '../../mocks/findings'
import { FindingDetail } from './FindingDetail'
import { READDED_REASON } from './hooks'
import { renderWithClient, useThreadServer, WithFindings } from './test-utils'

const PR = 18287
const { configure, mock } = useThreadServer()

function open() {
  return renderWithClient(
    <WithFindings pr={PR}>
      {(findings) => {
        const finding = findings.find((f) => f.key === THREAD_FINDING_KEY)
        return finding ? (
          <FindingDetail pr={PR} finding={finding} onBack={() => {}} initialTab="proposals" />
        ) : null
      }}
    </WithFindings>,
  )
}

describe('a reopen that needs a new id', () => {
  it('offers the re-add on the card, from the proposal’s stored text, then closes the proposal', async () => {
    configure({ reopenProposal: true })
    open()
    const card = await screen.findByRole('article', { name: /^Proposal:/ })
    fireEvent.click(within(card).getByRole('button', { name: /^Accept/ }))
    const alert = await within(card).findByRole('alert')
    expect(alert).toHaveTextContent('does not take 18287-W3 back under its id')
    fireEvent.click(within(alert).getByRole('button', { name: 'Re-add as a new finding' }))

    await waitFor(() => expect(mock().state.requests.at(-1)?.path).toMatch(/\/reject$/))
    const [add, reject] = mock().state.requests.slice(-2)
    expect(add).toMatchObject({ method: 'POST', path: `/api/prs/${PR}/findings` })
    expect(add.body).toMatchObject({
      severity: 'WARNING',
      title: 'Missing org scope on save',
      where: '`ExperimentService.java:204`',
      what: "Reopens 18287-W3. `save` writes without checking the caller's org.",
      failure: 'A user of one org overwrites another org’s experiment.',
      rule: 'Security - tenancy',
    })
    expect(reject).toMatchObject({
      path: '/api/edits/01JF5Q7A000000000000000ED7/reject',
      body: { reason: READDED_REASON },
    })
    expect(add.token).toMatch(/^mock-session-token-/)
  })

  it('says nothing of a re-add when the accept is refused for another reason', async () => {
    configure({})
    open()
    const card = await screen.findByRole('article', { name: /severity Warning → Nit/ })
    expect(within(card).queryByRole('button', { name: 'Re-add as a new finding' })).toBeNull()
  })
})
