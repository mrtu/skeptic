// The jobs routes mounted as the generated tree nests them: `/jobs/$id` is a child of `/jobs`, so the list must
// give way to the job page. The `-` keeps this file out of the route tree
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import {
  createMemoryHistory,
  createRootRoute,
  createRouter,
  Outlet,
  RouterProvider,
} from '@tanstack/react-router'
import { fireEvent, render, screen, waitFor } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { FINISHED_REVIEW } from '../mocks/jobs'
import { Route as JobRoute } from './jobs.$id'
import { Route as JobsRoute } from './jobs'

function mountJobs(at: string) {
  const root = createRootRoute({ component: () => <Outlet /> })
  const jobs = JobsRoute.update({ id: '/jobs', path: '/jobs', getParentRoute: () => root } as never)
  const job = JobRoute.update({
    id: '/jobs/$id',
    path: '/$id',
    getParentRoute: () => jobs,
  } as never)
  const router = createRouter({
    routeTree: root.addChildren([jobs.addChildren([job])]),
    history: createMemoryHistory({ initialEntries: [at] }),
  })
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  render(
    <QueryClientProvider client={client}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  )
  return router
}

describe('the jobs routes', () => {
  it('shows the job page, not the list, at /jobs/$id', async () => {
    mountJobs(`/jobs/${FINISHED_REVIEW}`)
    expect(await screen.findByText(FINISHED_REVIEW)).toBeInTheDocument()
    expect(screen.queryByRole('heading', { name: 'Jobs' })).toBeNull()
  })

  it('keeps the filters in the URL', async () => {
    const router = mountJobs('/jobs?status=SUCCEEDED&type=NOPE')
    await screen.findByRole('heading', { name: 'Jobs' })
    expect(screen.getByLabelText('Status')).toHaveValue('SUCCEEDED')
    expect(screen.getByLabelText('Type')).toHaveValue('')
    fireEvent.change(screen.getByLabelText('Type'), { target: { value: 'REVIEW' } })
    await waitFor(() =>
      expect(router.state.location.search).toEqual({ status: 'SUCCEEDED', type: 'REVIEW' }),
    )
  })
})
