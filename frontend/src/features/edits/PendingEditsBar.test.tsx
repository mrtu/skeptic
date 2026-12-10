import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { describe, expect, it } from 'vitest'
import { FindingActions } from './FindingActions'
import { PendingEditsBar } from './PendingEditsBar'
import { renderWithClient, useEditsServer, WithFindings } from './test-utils'
import type { ReadOnlyReason } from './hooks'

const PR = 18287
const LINT_FAILING_PR = 18300

const { server, mock, configure } = useEditsServer()

function renderBar(pr: number, readOnly?: ReadOnlyReason) {
  return renderWithClient(
    <WithFindings pr={pr}>
      {(findings) => (
        <>
          <PendingEditsBar pr={pr} findings={findings} readOnly={readOnly} pollMs={5} />
          {findings.map((f) => (
            <FindingActions key={f.key} pr={pr} finding={f} />
          ))}
        </>
      )}
    </WithFindings>,
  )
}

function bar() {
  return screen.getByRole('region', { name: 'Pending edits' })
}

async function changeSeverity(index: number, severity: string) {
  const selects = await screen.findAllByLabelText('Severity')
  fireEvent.change(selects[index], { target: { value: severity } })
}

describe('PendingEditsBar', () => {
  it('says there is nothing to export and disables export', async () => {
    renderBar(PR)
    expect(await screen.findByText('No pending edits')).toBeInTheDocument()
    expect(within(bar()).getByRole('button', { name: 'Export' })).toBeDisabled()
  })

  it('counts pending edits across findings', async () => {
    renderBar(PR)
    await changeSeverity(0, 'NIT')
    expect(await screen.findByText('1 pending edit on 1 finding')).toBeInTheDocument()
    await changeSeverity(0, 'WARNING')
    expect(await screen.findByText('2 pending edits on 1 finding')).toBeInTheDocument()
    await changeSeverity(1, 'NIT')
    expect(await screen.findByText('3 pending edits on 2 findings')).toBeInTheDocument()
    expect(within(bar()).getByRole('button', { name: 'Export' })).toBeEnabled()
  })

  it('exports with the session token, follows the job and clears the pending state', async () => {
    configure({ runningPolls: 2 })
    renderBar(PR)
    await changeSeverity(0, 'NIT')
    await screen.findByText('1 pending edit on 1 finding')

    fireEvent.click(within(bar()).getByRole('button', { name: 'Export' }))

    expect(await screen.findByText('Exporting')).toBeInTheDocument()
    expect(within(bar()).getByRole('button', { name: 'Export' })).toBeDisabled()
    expect(await screen.findByText('Exported to the review file')).toBeInTheDocument()
    // The findings are fetched again, and the export wrote the pending edits
    expect(await screen.findByText('No pending edits')).toBeInTheDocument()

    const exportCall = mock().state.requests.find((r) => r.path === `/api/prs/${PR}/export`)
    expect(exportCall?.token).toBe(mock().state.token)
    const link = within(bar()).getByRole('link')
    expect(link).toHaveAttribute('href', '/jobs/01JDEXP0000000000000000002')
  })

  it('exports on e in the page’s shortcut scope, and not while there is nothing to export (UX §1.7)', async () => {
    renderWithClient(
      <WithFindings pr={PR}>
        {(findings) => (
          <>
            <PendingEditsBar pr={PR} findings={findings} pollMs={5} shortcutScope="PR workspace" />
            {findings.map((f) => (
              <FindingActions key={f.key} pr={PR} finding={f} />
            ))}
          </>
        )}
      </WithFindings>,
    )
    const press = () => fireEvent.keyDown(document.body, { key: 'e' })
    await screen.findByText('No pending edits')
    press()
    expect(mock().state.requests.some((r) => r.path === `/api/prs/${PR}/export`)).toBe(false)
    await changeSeverity(0, 'NIT')
    await screen.findByText('1 pending edit on 1 finding')
    ;(document.activeElement as HTMLElement | null)?.blur()
    press()
    expect(
      await screen.findByText(/Export|Exporting/, { selector: '.export-job span' }),
    ).toBeTruthy()
    expect(mock().state.requests.some((r) => r.path === `/api/prs/${PR}/export`)).toBe(true)
  })

  it('says which edits lapsed when the export ends', async () => {
    configure({
      runningPolls: 1,
      jobOutcome: {
        status: 'SUCCEEDED',
        outcome:
          'succeeded: EXPORTED: 1 edit(s) written. 1 edit(s) lapsed: 18287-B1 is no longer in the <b>Findings</b> section',
      },
    })
    renderBar(PR)
    await changeSeverity(0, 'NIT')
    await screen.findByText('1 pending edit on 1 finding')
    fireEvent.click(within(bar()).getByRole('button', { name: 'Export' }))

    const outcome = await within(bar()).findByText(/1 edit\(s\) lapsed: 18287-B1/)
    expect(outcome).toHaveTextContent('<b>Findings</b>')
    expect(outcome.querySelector('b')).toBeNull()
  })

  it('shows a failed export job and its error as text', async () => {
    configure({
      runningPolls: 0,
      jobOutcome: { status: 'NEEDS_ATTENTION', error: 'lint <b>failed</b> after export' },
    })
    renderBar(PR)
    await changeSeverity(0, 'NIT')
    await screen.findByText('1 pending edit on 1 finding')
    fireEvent.click(within(bar()).getByRole('button', { name: 'Export' }))

    expect(await screen.findByText('Export ended needs attention')).toBeInTheDocument()
    const error = screen.getByText('lint <b>failed</b> after export')
    expect(error.querySelector('b')).toBeNull()
    // Nothing was written, so the edits stay pending and export can be tried again
    expect(screen.getByText('1 pending edit on 1 finding')).toBeInTheDocument()
    expect(within(bar()).getByRole('button', { name: 'Export' })).toBeEnabled()
  })

  it('says why a lint-failing file refused the export, and keeps export possible', async () => {
    configure({
      lintFailing: { [LINT_FAILING_PR]: ['Findings: <i>18300-S1</i> has no Where line'] },
    })
    renderBar(LINT_FAILING_PR)
    await changeSeverity(0, 'NIT')
    await screen.findByText('1 pending edit on 1 finding')
    fireEvent.click(within(bar()).getByRole('button', { name: 'Export' }))

    const notice = await screen.findByText(/Read-only review file/)
    const status = notice.closest('[role="status"]') as HTMLElement
    expect(status).toHaveTextContent('fails the linter')
    expect(status).toHaveTextContent('reach the agent at the next review')
    expect(
      within(status).getByText(
        'The review file fails the linter, so it is read-only until a review job fixes it',
      ),
    ).toBeInTheDocument()
    const errors = within(status).getByRole('list', { name: 'Lint errors' })
    expect(errors).toHaveTextContent('Findings: <i>18300-S1</i> has no Where line')
    expect(errors.querySelector('i')).toBeNull()

    // Shown once, in the notice, not again as an error
    expect(within(bar()).queryByRole('alert')).toBeNull()
    // Edits stay possible: they reach the agent through the next review
    await changeSeverity(0, 'WARNING')
    expect(await screen.findByText('2 pending edits on 1 finding')).toBeInTheDocument()
    // The refusal does not hold the button: once a review job fixes the file, export works again (U6-1)
    expect(within(bar()).getByRole('button', { name: 'Export' })).toBeEnabled()
    configure({ lintFailing: {} })
    fireEvent.click(within(bar()).getByRole('button', { name: 'Export' }))
    await waitFor(() => expect(screen.queryByText(/Read-only review file/)).toBeNull())
  })

  it('says what a refusal code means, not that the file fails the linter', async () => {
    server.use(
      http.post('/api/prs/:n/export', () =>
        HttpResponse.json(
          {
            title: 'Conflict',
            status: 409,
            code: 'PR_BUSY',
            detail: 'An export or a review of PR 18287 is queued or running',
            errors: [],
          },
          { status: 409, headers: { 'Content-Type': 'application/problem+json' } },
        ),
      ),
    )
    renderBar(PR)
    await changeSeverity(0, 'NIT')
    await screen.findByText('1 pending edit on 1 finding')
    fireEvent.click(within(bar()).getByRole('button', { name: 'Export' }))

    expect(
      await within(bar()).findByText(/queued or running. Export again once it ends/),
    ).toBeInTheDocument()
    expect(screen.queryByText(/Read-only review file/)).toBeNull()
    expect(screen.queryByText(/fails the linter/)).toBeNull()
    expect(within(bar()).getByRole('button', { name: 'Export' })).toBeEnabled()
  })

  it('says a resumable review holds the export, and a 409 without a code is no lint failure', async () => {
    let answer: Record<string, unknown> = {
      title: 'Conflict',
      status: 409,
      code: 'REVIEW_RESUMABLE',
      detail: 'Review 01JD can still be resumed',
      errors: ['<b>01JD</b> BUDGET_EXCEEDED'],
    }
    server.use(
      http.post('/api/prs/:n/export', () =>
        HttpResponse.json(answer, {
          status: 409,
          headers: { 'Content-Type': 'application/problem+json' },
        }),
      ),
    )
    renderBar(PR)
    await changeSeverity(0, 'NIT')
    await screen.findByText('1 pending edit on 1 finding')
    fireEvent.click(within(bar()).getByRole('button', { name: 'Export' }))

    const reasons = await within(bar()).findByRole('list', { name: 'Reasons' })
    expect(reasons).toHaveTextContent('<b>01JD</b> BUDGET_EXCEEDED')
    expect(reasons.querySelector('b')).toBeNull()
    expect(
      within(bar()).getByText(/can still be resumed. Resuming it after an export/),
    ).toBeInTheDocument()

    answer = { title: 'Conflict', status: 409, detail: 'Something else' }
    fireEvent.click(within(bar()).getByRole('button', { name: 'Export' }))
    expect(await within(bar()).findByText('The export was refused.')).toBeInTheDocument()
    expect(screen.queryByText(/Read-only review file/)).toBeNull()
  })

  it('dismisses the stopped review that holds the export, then exports', async () => {
    const review = '01JDREV0000000000000000001'
    configure({
      stoppedReviews: [
        {
          id: review,
          type: 'REVIEW',
          pr: PR,
          status: 'BUDGET_EXCEEDED',
          attempt: 1,
          createdAt: '2026-12-07T09:00:00Z',
        },
      ],
    })
    renderBar(PR)
    await changeSeverity(0, 'NIT')
    await screen.findByText('1 pending edit on 1 finding')
    fireEvent.click(within(bar()).getByRole('button', { name: 'Export' }))

    expect(
      await within(bar()).findByText(/resume it, start a new review, or dismiss it/),
    ).toBeInTheDocument()
    expect(within(bar()).queryByText(/cancel it/)).toBeNull()
    fireEvent.click(
      await within(bar()).findByRole('button', { name: 'Dismiss the stopped review' }),
    )

    expect(await within(bar()).findByText(/Review .* dismissed/)).toBeInTheDocument()
    expect(mock().state.requests.at(-1)).toMatchObject({
      method: 'POST',
      path: `/api/jobs/${review}/dismiss`,
      token: mock().state.token,
    })
    expect(within(bar()).queryByText(/can still be resumed/)).toBeNull()

    fireEvent.click(within(bar()).getByRole('button', { name: 'Export' }))
    expect(await within(bar()).findByText('Exported to the review file')).toBeInTheDocument()
  })

  it('dismisses the review the refusal names, not the newest stopped one, and reloads the findings (F17-2)', async () => {
    const named = '01JDREV0000000000000000001'
    const newer = '01JDREV0000000000000000002'
    configure({
      // The newer one stopped without a run, so it holds nothing: the app names the older one
      stoppedReviews: [
        {
          id: newer,
          type: 'REVIEW',
          pr: PR,
          status: 'BUDGET_EXCEEDED',
          attempt: 1,
          createdAt: '2026-12-07T10:00:00Z',
        },
        {
          id: named,
          type: 'REVIEW',
          pr: PR,
          status: 'BUDGET_EXCEEDED',
          attempt: 1,
          createdAt: '2026-12-07T09:00:00Z',
        },
      ],
      resumable: named,
    })
    renderBar(PR)
    await changeSeverity(0, 'NIT')
    await screen.findByText('1 pending edit on 1 finding')
    fireEvent.click(within(bar()).getByRole('button', { name: 'Export' }))
    const findingsBefore = mock().state.findingsReads
    fireEvent.click(
      await within(bar()).findByRole('button', { name: 'Dismiss the stopped review' }),
    )
    expect(
      await within(bar()).findByText(`Review ${named} dismissed`, { exact: false }),
    ).toBeInTheDocument()
    expect(mock().state.requests.at(-1)).toMatchObject({
      method: 'POST',
      path: `/api/jobs/${named}/dismiss`,
    })
    expect(mock().state.reviews.find((r) => r.id === newer)?.status).toBe('BUDGET_EXCEEDED')
    // Its discarded drafts leave the page: the findings are fetched again
    await waitFor(() => expect(mock().state.findingsReads).toBeGreaterThan(findingsBefore))

    fireEvent.click(within(bar()).getByRole('button', { name: 'Export' }))
    expect(await within(bar()).findByText('Exported to the review file')).toBeInTheDocument()
  })

  it('names the edits that lapsed, with their reason, as text', async () => {
    configure({
      closedEdits: {
        [PR]: [
          {
            id: '01JDCLS0000000000000000001',
            finding: '01JDED1T000000000000000001',
            kind: 'severity',
            payload: { severity: 'NIT' },
            createdAt: '2026-12-07T09:00:00Z',
            state: 'REPLACED',
            lapsed: true,
            reason: '<b>18287-B1</b> is no longer in the Findings section',
            closedBy: '01JDREV0000000000000000002',
            closedAt: '2026-12-07T09:30:00Z',
          },
          {
            id: '01JDCLS0000000000000000002',
            finding: '01JDED1T000000000000000001',
            kind: 'text',
            payload: {},
            createdAt: '2026-12-07T08:00:00Z',
            state: 'EXPORTED',
            lapsed: false,
            closedBy: '01JDEXP0000000000000000009',
            closedAt: '2026-12-07T08:30:00Z',
            exportedBy: '01JDEXP0000000000000000009',
          },
        ],
      },
    })
    renderBar(PR)
    await screen.findByRole('region', { name: 'Pending edits' })
    const lapsed = await within(bar()).findByRole('list', { name: 'Lapsed edits' })
    expect(within(lapsed).getAllByRole('listitem')).toHaveLength(1)
    expect(lapsed).toHaveTextContent('18287-B1')
    expect(lapsed).toHaveTextContent('Severity to NIT')
    expect(lapsed).toHaveTextContent('<b>18287-B1</b> is no longer in the Findings section')
    expect(lapsed.querySelector('b')).toBeNull()
    expect(
      within(lapsed).getByRole('link', { name: /01JDREV0000000000000000002/ }),
    ).toHaveAttribute('href', '/jobs/01JDREV0000000000000000002')
    // When it lapsed: a lapse from last month is not news (F17-3)
    const when = lapsed.querySelector('time')
    expect(when?.getAttribute('dateTime')).toBe('2026-12-07T09:30:00Z')
    expect(when?.textContent).toMatch(/7 Dec 2026/)
  })

  it('finds a lapse behind more edits than one page of closed edits (F17-3)', async () => {
    const replaced = Array.from({ length: 60 }, (_, i) => ({
      id: `01JDCLS00000000000000001${String(i).padStart(2, '0')}`,
      finding: '01JDED1T000000000000000001',
      kind: 'severity' as const,
      payload: { severity: 'NIT' as const },
      createdAt: '2026-12-07T10:00:00Z',
      state: 'REPLACED' as const,
      lapsed: false,
      closedBy: 'user',
      closedAt: '2026-12-07T10:30:00Z',
    }))
    configure({
      closedEdits: {
        [PR]: [
          ...replaced,
          {
            id: '01JDCLS0000000000000000001',
            finding: '01JDED1T000000000000000001',
            kind: 'severity',
            payload: { severity: 'NIT' },
            createdAt: '2026-12-07T09:00:00Z',
            state: 'REPLACED',
            lapsed: true,
            reason: '18287-B1 is no longer in the Findings section',
            closedBy: '01JDREV0000000000000000002',
            closedAt: '2026-12-07T09:30:00Z',
          },
        ],
      },
    })
    renderBar(PR)
    await screen.findByRole('region', { name: 'Pending edits' })
    const lapsed = await within(bar()).findByRole('list', { name: 'Lapsed edits' })
    expect(lapsed).toHaveTextContent('18287-B1 is no longer in the Findings section')
  })

  it('keeps following an export a restart interrupted until it ends', async () => {
    configure({ runningPolls: 1, interruptedPolls: 2 })
    renderBar(PR)
    await changeSeverity(0, 'NIT')
    await screen.findByText('1 pending edit on 1 finding')
    fireEvent.click(within(bar()).getByRole('button', { name: 'Export' }))

    expect(await screen.findByText(/Export interrupted by a restart/)).toBeInTheDocument()
    expect(within(bar()).getByRole('button', { name: 'Export' })).toBeDisabled()
    expect(await screen.findByText('Exported to the review file')).toBeInTheDocument()
    expect(await screen.findByText('No pending edits')).toBeInTheDocument()
  })

  it('holds export and says why when the app takes no edits', async () => {
    renderWithClient(
      <WithFindings pr={PR}>
        {(findings) => (
          <PendingEditsBar
            pr={PR}
            findings={[
              {
                ...findings[0],
                pendingEdits: [
                  { id: 'e', kind: 'severity', payload: {}, createdAt: '2026-12-07T10:00:00Z' },
                ],
              },
            ]}
            blocked="The linter does not accept a human pass yet"
          />
        )}
      </WithFindings>,
    )
    expect(await screen.findByRole('status')).toHaveTextContent(
      'The linter does not accept a human pass yet',
    )
    expect(within(bar()).getByRole('button', { name: 'Export' })).toBeDisabled()
  })

  it('is read-only from the start when told so', async () => {
    renderBar(PR, { reason: 'Lint failed at import', errors: ['Verdict missing'] })
    await changeSeverity(0, 'NIT')
    await screen.findByText('1 pending edit on 1 finding')

    expect(within(bar()).getByRole('button', { name: 'Export' })).toBeDisabled()
    expect(screen.getByText('Lint failed at import')).toBeInTheDocument()
    expect(screen.getByText('Verdict missing')).toBeInTheDocument()
    expect(mock().state.requests.some((r) => r.path.endsWith('/export'))).toBe(false)
  })

  it('shows another export failure as an error and leaves export enabled', async () => {
    server.use(
      http.post('/api/prs/:n/export', () =>
        HttpResponse.json(
          { title: 'Not Found', status: 404, detail: 'No review file for this PR' },
          { status: 404, headers: { 'Content-Type': 'application/problem+json' } },
        ),
      ),
    )
    renderBar(PR)
    await changeSeverity(0, 'NIT')
    await screen.findByText('1 pending edit on 1 finding')
    fireEvent.click(within(bar()).getByRole('button', { name: 'Export' }))

    expect(await within(bar()).findByRole('alert')).toHaveTextContent('No review file for this PR')
    expect(screen.queryByText(/Read-only review file/)).toBeNull()
    await waitFor(() => expect(within(bar()).getByRole('button', { name: 'Export' })).toBeEnabled())
  })

  it('stops following a job it cannot read, says so, and allows another export', async () => {
    let polls = 0
    server.use(
      http.get('/api/jobs/:id', () => {
        polls += 1
        return HttpResponse.json(
          { title: 'Not Found', status: 404, detail: 'No such job' },
          { status: 404, headers: { 'Content-Type': 'application/problem+json' } },
        )
      }),
    )
    renderBar(PR)
    await changeSeverity(0, 'NIT')
    await screen.findByText('1 pending edit on 1 finding')
    fireEvent.click(within(bar()).getByRole('button', { name: 'Export' }))

    expect(await within(bar()).findByRole('alert')).toHaveTextContent('No such job')
    await waitFor(() => expect(within(bar()).getByRole('button', { name: 'Export' })).toBeEnabled())
    const seen = polls
    await new Promise((r) => setTimeout(r, 50))
    expect(polls).toBe(seen)
  })
})
