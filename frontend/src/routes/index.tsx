import { createFileRoute } from '@tanstack/react-router'
import { QueueScreen } from '../features/jobs/QueueScreen'

export const Route = createFileRoute('/')({
  component: QueueScreen,
})
