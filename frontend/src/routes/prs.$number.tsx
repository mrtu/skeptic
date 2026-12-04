import { createFileRoute } from '@tanstack/react-router'

export const Route = createFileRoute('/prs/$number')({
  component: () => {
    const { number } = Route.useParams()
    return (
      <div>
        <h1>PR #{number}</h1>
        <p>Placeholder for PR review</p>
      </div>
    )
  },
})
