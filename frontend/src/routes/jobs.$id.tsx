import { createFileRoute } from '@tanstack/react-router'
import { JobDetailScreen } from '../features/jobs/JobDetailScreen'

export const Route = createFileRoute('/jobs/$id')({
  component: JobDetailScreen,
})
