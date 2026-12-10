import { createFileRoute } from '@tanstack/react-router'
import { QUEUE_FILTERS, QueueScreen, type QueueFilter } from '../features/jobs/QueueScreen'

interface QueueSearch {
  filter?: QueueFilter
}

export const Route = createFileRoute('/')({
  // The filter tab lives in the URL, so back, forward and links keep it. Anything else is All
  validateSearch: (search: Record<string, unknown>): QueueSearch => {
    const filter = search.filter
    return QUEUE_FILTERS.includes(filter as QueueFilter) && filter !== 'all'
      ? { filter: filter as QueueFilter }
      : {}
  },
  component: QueueRoute,
})

function QueueRoute() {
  const { filter } = Route.useSearch()
  const navigate = Route.useNavigate()
  return (
    <QueueScreen
      filter={filter ?? 'all'}
      onFilterChange={(next) =>
        void navigate({ search: next === 'all' ? {} : { filter: next }, replace: true })
      }
    />
  )
}
