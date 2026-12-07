import { fireEvent, screen, within } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { describe, expect, it, vi } from 'vitest'
import { AddFindingForm, type Selection } from './AddFindingForm'
import { PendingEditsBar } from './PendingEditsBar'
import { renderWithClient, useEditsServer, WithFindings } from './test-utils'

const PR = 18287
const SELECTION: Selection = {
  head: 'a3b79471234567890abcdef1234567890abcdef1',
  path: 'polymon/dao/ExperimentDao.java',
  side: 'HEAD',
  lines: { start: 41, end: 43 },
}

const { server, mock } = useEditsServer()

function renderForm(selection: Selection = SELECTION, onAdded = vi.fn(), onCancel?: () => void) {
  renderWithClient(
    <WithFindings pr={PR}>
      {(findings) => (
        <>
          <PendingEditsBar pr={PR} findings={findings} />
          <ul aria-label="Titles">
            {findings.map((f) => (
              <li key={f.key}>{f.title}</li>
            ))}
          </ul>
          <AddFindingForm pr={PR} selection={selection} onAdded={onAdded} onCancel={onCancel} />
        </>
      )}
    </WithFindings>,
  )
  return onAdded
}

describe('AddFindingForm', () => {
  it('says where the finding goes', async () => {
    renderForm()
    expect(
      await screen.findByText('polymon/dao/ExperimentDao.java:41-43 (head)'),
    ).toBeInTheDocument()
  })

  it('names a single base line', async () => {
    renderForm({ path: 'a/B.java', side: 'BASE', lines: { start: 7, end: 7 } })
    expect(await screen.findByText('a/B.java:7 (base)')).toBeInTheDocument()
  })

  it('adds a finding at the selection, pending until export', async () => {
    const onAdded = renderForm()
    const form = await screen.findByRole('form', { name: 'Add finding' })
    const add = within(form).getByRole('button', { name: 'Add finding' })
    expect(add).toBeDisabled()

    fireEvent.change(within(form).getByLabelText(/Severity/), { target: { value: 'BLOCKER' } })
    fireEvent.click(within(form).getByLabelText(/Introduced by this PR/))
    fireEvent.change(within(form).getByLabelText('Title'), {
      target: { value: '  Cache key misses the org  ' },
    })
    fireEvent.change(within(form).getByLabelText('Text'), {
      target: { value: 'Two orgs share it.' },
    })
    fireEvent.click(add)

    const titles = screen.getByRole('list', { name: 'Titles' })
    expect(await within(titles).findByText('Cache key misses the org')).toBeInTheDocument()
    expect(await screen.findByText('1 pending edit on 1 finding')).toBeInTheDocument()

    const request = mock().state.requests[0]
    expect(request).toMatchObject({ method: 'POST', path: `/api/prs/${PR}/findings` })
    expect(request.token).toBe(mock().state.token)
    expect(request.body).toEqual({
      severity: 'BLOCKER',
      introduced: 'PRE_EXISTING',
      title: 'Cache key misses the org',
      body: 'Two orgs share it.',
      anchor: SELECTION,
    })
    expect(onAdded).toHaveBeenCalledWith(
      expect.objectContaining({ origin: 'HUMAN', title: 'Cache key misses the org' }),
    )
  })

  it('defaults to a warning introduced by the PR', async () => {
    renderForm()
    const form = await screen.findByRole('form', { name: 'Add finding' })
    fireEvent.change(within(form).getByLabelText('Title'), { target: { value: 'T' } })
    fireEvent.click(within(form).getByRole('button', { name: 'Add finding' }))
    await screen.findByText('1 pending edit on 1 finding')
    expect(mock().state.requests[0].body).toMatchObject({
      severity: 'WARNING',
      introduced: 'INTRODUCED',
      body: '',
    })
  })

  it('refuses a blank title and a range that ends before it starts', async () => {
    renderForm({ ...SELECTION, lines: { start: 9, end: 3 } })
    const form = await screen.findByRole('form', { name: 'Add finding' })
    fireEvent.change(within(form).getByLabelText('Title'), { target: { value: 'Fine' } })
    expect(within(form).getByRole('alert')).toHaveTextContent('ends before it starts')
    expect(within(form).getByRole('button', { name: 'Add finding' })).toBeDisabled()
    fireEvent.submit(form)
    expect(mock().state.requests).toHaveLength(0)
  })

  it('previews the text through the sanitiser', async () => {
    renderForm()
    const form = await screen.findByRole('form', { name: 'Add finding' })
    fireEvent.change(within(form).getByLabelText('Text'), {
      target: { value: '<img src=x onerror=alert(1)> ![t](https://evil.example/t.gif)' },
    })
    const preview = within(form).getByLabelText('Preview')
    expect(preview.querySelector('.safe-markdown')).not.toBeNull()
    expect(preview.querySelector('img')).toBeNull()
    expect(preview).toHaveTextContent('remote image blocked')
  })

  it('shows a refusal and keeps what was typed', async () => {
    server.use(
      http.post('/api/prs/:n/findings', () =>
        HttpResponse.json(
          { title: 'Bad Request', status: 400, detail: 'The anchor is outside the diff' },
          { status: 400, headers: { 'Content-Type': 'application/problem+json' } },
        ),
      ),
    )
    const onAdded = renderForm()
    const form = await screen.findByRole('form', { name: 'Add finding' })
    fireEvent.change(within(form).getByLabelText('Title'), { target: { value: 'Kept' } })
    fireEvent.click(within(form).getByRole('button', { name: 'Add finding' }))

    expect(await within(form).findByRole('alert')).toHaveTextContent(
      'The anchor is outside the diff',
    )
    expect(within(form).getByLabelText('Title')).toHaveValue('Kept')
    expect(onAdded).not.toHaveBeenCalled()
  })

  it('cancels', async () => {
    const onCancel = vi.fn()
    renderForm(SELECTION, vi.fn(), onCancel)
    fireEvent.click(await screen.findByRole('button', { name: 'Cancel' }))
    expect(onCancel).toHaveBeenCalled()
  })
})
