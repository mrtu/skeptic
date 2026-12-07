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
    fireEvent.click(screen.getByRole('button', { name: 'Accept' }))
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

  it('makes a lint-failing file read-only after a refused export, and says why', async () => {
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

    expect(within(bar()).getByRole('button', { name: 'Export' })).toBeDisabled()
    // Shown once, in the notice, not again as an error
    expect(within(bar()).queryByRole('alert')).toBeNull()
    // Edits stay possible: they reach the agent through the next review
    await changeSeverity(0, 'WARNING')
    expect(await screen.findByText('2 pending edits on 1 finding')).toBeInTheDocument()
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
