import { createFileRoute, Outlet, useChildMatches } from '@tanstack/react-router'
import { JobListScreen, parseJobFilters, type JobFilters } from '../features/jobs/JobListScreen'

export const Route = createFileRoute('/jobs')({
  // Filters by status and type live in the URL. Unknown values are dropped
  validateSearch: (search: Record<string, unknown>): JobFilters => parseJobFilters(search),
  component: JobsRoute,
})

/** `/jobs` is also the parent of `/jobs/$id`: the job's page replaces the list when one is open. */
function JobsRoute() {
  const children = useChildMatches()
  const filters = Route.useSearch()
  const navigate = Route.useNavigate()
  if (children.length > 0) return <Outlet />
  return (
    <JobListScreen
      filters={filters}
      onFiltersChange={(next) => void navigate({ search: next, replace: true })}
    />
  )
}
