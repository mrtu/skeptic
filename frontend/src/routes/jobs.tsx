import { createFileRoute } from '@tanstack/react-router'
import { JobListScreen } from '../features/jobs/JobListScreen'

export const Route = createFileRoute('/jobs')({
  component: JobListScreen,
})
