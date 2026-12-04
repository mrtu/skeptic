import { createFileRoute } from '@tanstack/react-router'

export const Route = createFileRoute('/jobs')({
  component: () => (
    <div>
      <h1>Jobs</h1>
      <p>Placeholder for job list</p>
    </div>
  ),
})
