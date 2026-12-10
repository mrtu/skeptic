import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import { forgetSessionToken } from '../../api/client'
import type { components } from '../../api/schema'
import { handlers } from '../../mocks/handlers'
import { contextLength, estimateCost, StartReviewDialog } from './StartReviewDialog'
import { mountScreen } from './test-utils'

type NewJob = components['schemas']['NewJob']
type ReviewRun = components['schemas']['ReviewRun']

const server = setupServer(...handlers)
let posted: NewJob[] = []

beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
beforeEach(() => {
  forgetSessionToken()
  posted = []
  server.use(
    http.post('/api/jobs', async ({ request }) => {
      const body = (await request.json()) as NewJob
      posted.push(body)
      return HttpResponse.json(
        {
          id: '01JEX0QUEUED0000000000000Q',
          type: 'REVIEW',
          pr: body.pr,
          status: 'QUEUED',
          attempt: 0,
          createdAt: '2026-12-10T10:00:00Z',
        },
        { status: 202 },
      )
    }),
  )
})
afterEach(() => server.resetHandlers())
afterAll(() => server.close())

const LAST: ReviewRun = {
  kind: 'RE_REVIEW',
  source: 'SKEPTIC',
  date: '2026-12-08T13:00:00Z',
  model: 'opus',
  effort: 'high',
  costUsd: 4.1,
}

function mountDialog(onStarted = vi.fn(), onClose = vi.fn()) {
  const Screen = () => (
    <StartReviewDialog
      open
      onClose={onClose}
      pr={18301}
      head="c5d0a6f1234567890abcdef1234567890abcdef3"
      rereview
      lastRun={LAST}
      onStarted={onStarted}
    />
  )
  mountScreen(Screen)
  return { onStarted, onClose }
}

describe('StartReviewDialog', () => {
  it('defaults to the last run’s model and effort and shows the head and the cost range', async () => {
    mountDialog()
    const dialog = await screen.findByRole('dialog', { name: 'Re-review #18301' })
    expect(within(dialog).getByLabelText('Model')).toHaveValue('opus')
    expect(within(dialog).getByLabelText('Effort')).toHaveValue('high')
    expect(within(dialog).getByText('c5d0a6f')).toBeInTheDocument()
    // The PR's two earlier Skeptic runs cost $4.10 and $5.20
    expect(await within(dialog).findByText('$4.10-$5.20, as earlier runs')).toBeInTheDocument()
  })

  it('offers the models and efforts the app allows, and its budget, on a first review (U7-3)', async () => {
    const Screen = () => <StartReviewDialog open onClose={vi.fn()} pr={18304} />
    mountScreen(Screen)
    const dialog = await screen.findByRole('dialog', { name: 'Review #18304' })
    const options = (label: string) =>
      [...within(dialog).getByLabelText(label).querySelectorAll('option')].map((o) => o.textContent)
    await waitFor(() => expect(options('Model')).toEqual(['App default (opus)', 'opus', 'sonnet']))
    expect(options('Effort')).toEqual([
      'App default (high)',
      'high',
      'low',
      'medium',
      'xhigh',
      'max',
    ])
    expect(within(dialog).getByText('Budget per call').nextElementSibling).toHaveTextContent(
      '$15.00',
    )
  })

  it('sends the context in params and closes once queued', async () => {
    const { onStarted, onClose } = mountDialog()
    const dialog = await screen.findByRole('dialog', { name: 'Re-review #18301' })
    fireEvent.change(within(dialog).getByLabelText('Effort'), { target: { value: 'max' } })
    fireEvent.change(within(dialog).getByLabelText('Context for this review'), {
      target: { value: '  Is the archive path scoped by org?  ' },
    })
    expect(within(dialog).getByText('34 / 2,000 characters')).toBeInTheDocument()
    fireEvent.click(within(dialog).getByRole('button', { name: 'Start re-review' }))
    await waitFor(() => expect(onStarted).toHaveBeenCalled())
    expect(onClose).toHaveBeenCalled()
    expect(posted).toEqual([
      {
        type: 'REVIEW',
        pr: 18301,
        params: { model: 'opus', effort: 'max', context: 'Is the archive path scoped by org?' },
      },
    ])
  })

  it('counts characters as the app does and refuses more than 2,000', async () => {
    mountDialog()
    const dialog = await screen.findByRole('dialog', { name: 'Re-review #18301' })
    const field = within(dialog).getByLabelText('Context for this review')
    fireEvent.change(field, { target: { value: '🙂'.repeat(2001) } })
    expect(within(dialog).getByText('2,001 / 2,000 characters')).toHaveAttribute('data-over')
    expect(field).toHaveAttribute('aria-invalid', 'true')
    expect(within(dialog).getByRole('button', { name: 'Start re-review' })).toBeDisabled()
    expect(contextLength('  🙂a  ')).toBe(2)
  })

  it('shows the app’s 400 as text and stays open', async () => {
    server.use(
      http.post('/api/jobs', () =>
        HttpResponse.json(
          {
            status: 400,
            detail: 'params.model must be one of [opus] <b>(skeptic.review.allowed-models)</b>',
          },
          { status: 400 },
        ),
      ),
    )
    const { onClose } = mountDialog()
    const dialog = await screen.findByRole('dialog', { name: 'Re-review #18301' })
    fireEvent.click(within(dialog).getByRole('button', { name: 'Start re-review' }))
    const alert = await within(dialog).findByRole('alert')
    expect(alert).toHaveTextContent(
      'params.model must be one of [opus] <b>(skeptic.review.allowed-models)</b>',
    )
    expect(alert.querySelector('b')).toBeNull()
    expect(onClose).not.toHaveBeenCalled()
  })

  it('estimates from earlier Skeptic runs only, else the typical range', () => {
    expect(estimateCost([])).toBe('about $3-8')
    expect(estimateCost([{ kind: 'INITIAL', source: 'FILE_LOG', date: '2026-12-01' }])).toBe(
      'about $3-8',
    )
    expect(estimateCost([LAST])).toBe('about $4.10, as the last run')
  })
})
