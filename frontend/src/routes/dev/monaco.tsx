import { createFileRoute } from '@tanstack/react-router'
import { lazy, Suspense } from 'react'

const MonacoDemo = lazy(() => import('./-MonacoDemo'))

export const Route = createFileRoute('/dev/monaco')({
  component: () => (
    <div>
      <h1>Monaco Editor Test</h1>
      <Suspense fallback={<p>Opening the editor...</p>}>
        <MonacoDemo />
      </Suspense>
    </div>
  ),
})
