import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, within } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import { afterAll, afterEach, beforeAll, describe, expect, it } from 'vitest'
import { ReplayMissesPanel } from './ReplayMissesPanel'

const JOB = '01JDJOB0000000000000000001'
const server = setupServer()

beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
afterEach(() => server.resetHandlers())
afterAll(() => server.close())

function renderPanel() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  render(
    <QueryClientProvider client={client}>
      <ReplayMissesPanel jobId={JOB} />
    </QueryClientProvider>,
  )
}

describe('ReplayMissesPanel', () => {
  it('shows the misses and the repeats as text', async () => {
    server.use(
      http.get(`/api/jobs/${JOB}/replay-misses`, () =>
        HttpResponse.json({
          misses: [{ cli: 'gh', argv: ['api', '<img src=x onerror=alert(1)>'] }],
          repeats: [{ cli: 'linear', argv: ['issue', 'view'], call: 2, replayed: 0 }],
          truncated: true,
        }),
      ),
    )
    renderPanel()

    const misses = await screen.findByRole('region', { name: 'Calls not recorded at sync' })
    expect(within(misses).getByText('api <img src=x onerror=alert(1)>')).toBeInTheDocument()
    expect(misses.querySelector('img')).toBeNull()
    const repeats = screen.getByRole('region', { name: 'Calls made more often than recorded' })
    expect(within(repeats).getByText('issue view')).toBeInTheDocument()
    expect(within(repeats).getByText('call 3 got recording 1')).toBeInTheDocument()
    expect(screen.getByRole('status')).toHaveTextContent('only the start is shown')
  })

  it('says when there is nothing to show', async () => {
    server.use(
      http.get(`/api/jobs/${JOB}/replay-misses`, () =>
        HttpResponse.json({ misses: [], repeats: [], truncated: false }),
      ),
    )
    renderPanel()
    expect(await screen.findByText('No replay misses')).toBeInTheDocument()
    expect(screen.getByText('No repeated calls')).toBeInTheDocument()
    expect(screen.queryByRole('status')).toBeNull()
  })

  it('says when the logs could not be loaded', async () => {
    server.use(
      http.get(`/api/jobs/${JOB}/replay-misses`, () =>
        HttpResponse.json({ title: 'Not Found', status: 404 }, { status: 404 }),
      ),
    )
    renderPanel()
    expect(await screen.findByRole('alert')).toHaveTextContent('Could not load the replay logs')
  })
})
