import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { describe, expect, it } from 'vitest'
import { FindingActions } from './FindingActions'
import { renderWithClient, useEditsServer, WithFindings } from './test-utils'

const PR = 18287
const OPEN = '01JDED1T000000000000000001'
const DRAFT = '01JDED1T000000000000000002'

const { server, mock } = useEditsServer()

function renderFinding(key: string) {
  return renderWithClient(
    <WithFindings pr={PR}>
      {(findings) => {
        const finding = findings.find((f) => f.key === key)
        return finding ? <FindingActions pr={PR} finding={finding} /> : null
      }}
    </WithFindings>,
  )
}

function fill(form: HTMLElement, values: Record<string, string>) {
  for (const [label, value] of Object.entries(values)) {
    fireEvent.change(within(form).getByLabelText(label), { target: { value } })
  }
}

function lastRequest() {
  const requests = mock().state.requests
  return requests[requests.length - 1]
}

describe('FindingActions', () => {
  it("accepts a draft with the skill's fields and shows the pending edit", async () => {
    renderFinding(DRAFT)
    fireEvent.click(await screen.findByRole('button', { name: 'Accept' }))

    const form = screen.getByRole('form', { name: 'Accept draft' })
    const confirm = within(form).getByRole('button', { name: 'Confirm accept' })
    expect(within(form).getByLabelText('Title')).toHaveValue('Draft: retry loop has no back-off')
    expect(confirm).toBeDisabled()
    expect(within(form).getByRole('list', { name: 'Missing fields' })).toHaveTextContent(
      'Where is required',
    )
    fill(form, {
      Where: '`polymon/jobs/Retrier.java:12-20`',
      What: 'The loop retries at once.',
      Failure: 'A down service gets a burst of calls.',
      Rule: 'Resilience - back-off',
    })
    fireEvent.click(confirm)

    const pending = await screen.findByRole('list', { name: 'Pending edits' })
    expect(within(pending).getByText('Accepted')).toBeInTheDocument()
    expect(lastRequest()).toMatchObject({
      method: 'PATCH',
      path: `/api/findings/${DRAFT}`,
      body: {
        accept: {
          title: 'Draft: retry loop has no back-off',
          where: '`polymon/jobs/Retrier.java:12-20`',
          what: 'The loop retries at once.',
          failure: 'A down service gets a burst of calls.',
          rule: 'Resilience - back-off',
        },
      },
      token: mock().state.token,
    })
    // Accepted, so no longer a draft
    expect(screen.queryByRole('button', { name: 'Accept' })).toBeNull()
  })

  it('offers accept only for drafts', async () => {
    renderFinding(OPEN)
    await screen.findByRole('button', { name: 'Edit' })
    expect(screen.queryByRole('button', { name: 'Accept' })).toBeNull()
  })

  it('voids with a reason', async () => {
    renderFinding(OPEN)
    fireEvent.click(await screen.findByRole('button', { name: 'Void' }))

    const confirm = screen.getByRole('button', { name: 'Confirm void' })
    expect(confirm).toBeDisabled()
    fireEvent.change(screen.getByLabelText('Reason for voiding'), { target: { value: '   ' } })
    expect(confirm).toBeDisabled()
    fireEvent.change(screen.getByLabelText('Reason for voiding'), {
      target: { value: '  Guarded upstream  ' },
    })
    fireEvent.click(confirm)

    expect(await screen.findByText('Voided - Guarded upstream')).toBeInTheDocument()
    expect(lastRequest().body).toEqual({ void: { reason: 'Guarded upstream' } })
    expect(screen.queryByRole('button', { name: 'Void' })).toBeNull()
    expect(screen.queryByLabelText('Reason for voiding')).toBeNull()
  })

  it('cancels a void without a request', async () => {
    renderFinding(OPEN)
    fireEvent.click(await screen.findByRole('button', { name: 'Void' }))
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }))
    expect(screen.queryByLabelText('Reason for voiding')).toBeNull()
    expect(mock().state.requests).toHaveLength(0)
  })

  it('changes severity', async () => {
    renderFinding(OPEN)
    const select = await screen.findByLabelText('Severity')
    expect(select).toHaveValue('BLOCKER')
    fireEvent.change(select, { target: { value: 'NIT' } })

    expect(await screen.findByText('Severity to NIT')).toBeInTheDocument()
    expect(lastRequest().body).toEqual({ severity: 'NIT' })
    expect(screen.getByLabelText('Severity')).toHaveValue('NIT')
  })

  it('does not send a severity that did not change', async () => {
    renderFinding(OPEN)
    fireEvent.change(await screen.findByLabelText('Severity'), { target: { value: 'BLOCKER' } })
    expect(mock().state.requests).toHaveLength(0)
  })

  it("edits the skill's fields, filled from the review file, and sends only the changed ones", async () => {
    renderFinding(OPEN)
    fireEvent.click(await screen.findByRole('button', { name: 'Edit' }))

    const form = screen.getByRole('form', { name: 'Edit finding text' })
    const save = within(form).getByRole('button', { name: 'Save' })
    expect(save).toBeDisabled()
    expect(within(form).queryByLabelText('Text')).toBeNull()
    expect(within(form).getByLabelText('Title')).toHaveValue(
      'Experiment lookup skips the org scope',
    )
    expect(within(form).getByLabelText('Where')).toHaveValue(
      '`polymon/dao/ExperimentDao.java:40-44`',
    )
    expect(within(form).getByLabelText('Failure')).toHaveValue(
      'One org reads the experiments of another.',
    )

    fill(form, { Title: '' })
    expect(save).toBeDisabled()
    fill(form, { Title: ' New title ', What: 'The DAO drops `orgId`.' })
    fireEvent.click(save)

    expect(await screen.findByText('Title or text edited')).toBeInTheDocument()
    expect(lastRequest().body).toEqual({
      text: { title: 'New title', what: 'The DAO drops `orgId`.' },
    })
    expect(screen.queryByRole('button', { name: 'Save' })).toBeNull()
  })

  it('disables every action and says why when the app takes no edits', async () => {
    renderWithClient(
      <WithFindings pr={PR}>
        {(findings) => (
          <FindingActions pr={PR} finding={findings[0]} blocked="Edits are off <b>now</b>" />
        )}
      </WithFindings>,
    )
    expect(await screen.findByRole('status')).toHaveTextContent('Edits are off <b>now</b>')
    expect(screen.getByLabelText('Severity')).toBeDisabled()
    expect(screen.getByRole('button', { name: 'Void' })).toBeDisabled()
    expect(screen.getByRole('button', { name: 'Edit' })).toBeDisabled()
  })

  it('sends the session token, and asks for a new one after a 403', async () => {
    renderFinding(OPEN)
    const select = await screen.findByLabelText('Severity')
    // The app restarted: the old token is refused once
    fireEvent.change(select, { target: { value: 'WARNING' } })
    await screen.findByText('Severity to WARNING')
    mock().state.token = 'a-new-token-after-restart-00000000000'

    fireEvent.change(screen.getByLabelText('Severity'), { target: { value: 'NIT' } })
    await screen.findByText('Severity to NIT')

    const tokens = mock().state.requests.map((r) => r.token)
    expect(tokens).toEqual([
      'mock-edits-session-token-0000000000000001',
      'mock-edits-session-token-0000000000000001',
      'a-new-token-after-restart-00000000000',
    ])
  })

  it('shows a refusal from the app as text', async () => {
    server.use(
      http.patch('/api/findings/:key', () =>
        HttpResponse.json(
          {
            title: 'Bad Request',
            status: 400,
            detail: '<img src=x onerror=alert(1)> refused',
            errors: ['<b>bold</b>'],
          },
          { status: 400, headers: { 'Content-Type': 'application/problem+json' } },
        ),
      ),
    )
    renderFinding(OPEN)
    fireEvent.click(await screen.findByRole('button', { name: 'Void' }))
    fireEvent.change(screen.getByLabelText('Reason for voiding'), { target: { value: 'x' } })
    fireEvent.click(screen.getByRole('button', { name: 'Confirm void' }))

    const alert = await screen.findByRole('alert')
    expect(alert).toHaveTextContent('<img src=x onerror=alert(1)> refused')
    expect(alert).toHaveTextContent('<b>bold</b>')
    expect(alert.querySelector('img, b')).toBeNull()
    // The form stays open so the user can try again
    expect(screen.getByLabelText('Reason for voiding')).toBeInTheDocument()
  })

  it('renders untrusted pending payloads as text', async () => {
    renderFinding(OPEN)
    fireEvent.click(await screen.findByRole('button', { name: 'Void' }))
    fireEvent.change(screen.getByLabelText('Reason for voiding'), {
      target: { value: '<script>alert(1)</script>' },
    })
    fireEvent.click(screen.getByRole('button', { name: 'Confirm void' }))

    const pending = await screen.findByRole('list', { name: 'Pending edits' })
    expect(pending).toHaveTextContent('Voided - <script>alert(1)</script>')
    expect(pending.querySelector('script')).toBeNull()
  })

  it('disables the actions while an edit is in flight', async () => {
    let release: () => void = () => {}
    server.use(
      http.patch('/api/findings/:key', async () => {
        await new Promise<void>((r) => (release = r))
        return HttpResponse.json(mock().state.findings[0])
      }),
    )
    renderFinding(OPEN)
    fireEvent.change(await screen.findByLabelText('Severity'), { target: { value: 'NIT' } })
    await waitFor(() => expect(screen.getByLabelText('Severity')).toBeDisabled())
    expect(screen.getByRole('button', { name: 'Void' })).toBeDisabled()
    release()
    await waitFor(() => expect(screen.getByLabelText('Severity')).not.toBeDisabled())
  })
})
