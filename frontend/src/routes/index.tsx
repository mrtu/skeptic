import { createFileRoute } from '@tanstack/react-router'

export const Route = createFileRoute('/')({
  component: () => (
    <div>
      <h1>PR Queue</h1>
      <p>Placeholder for PR review queue</p>
    </div>
  ),
})
