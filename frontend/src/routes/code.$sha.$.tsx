import { createFileRoute, useNavigate, useRouterState } from '@tanstack/react-router'
import { useCallback } from 'react'
import {
  CodeScreen,
  lineHash,
  parseCodePath,
  parseLineHash,
  type TrailEntry,
} from '../features/code'

const SHA = /^[0-9a-f]{40}$/

/** `/code/<sha>/<path>#L120`: any file at a pinned commit (DESIGN §11.1). `?base=<sha>` offers a comparison. */
export const Route = createFileRoute('/code/$sha/$')({
  validateSearch: (search: Record<string, unknown>): { base?: string } =>
    typeof search.base === 'string' && SHA.test(search.base) ? { base: search.base } : {},
  component: CodeRoute,
})

function CodeRoute() {
  const params = Route.useParams()
  const { base } = Route.useSearch()
  // Commit, path and line all from one location: while a navigation loads, the params and the hash can each
  // belong to a different one, and the trail would record a place nobody went to
  const pathname = useRouterState({ select: (state) => state.location.pathname })
  const hash = useRouterState({ select: (state) => state.location.hash })
  const navigate = useNavigate()
  const here = parseCodePath(pathname)
  const sha = here?.sha ?? params.sha
  const path = here?.path ?? params._splat ?? ''
  const { line, column } = parseLineHash(hash)

  const onNavigate = useCallback(
    (entry: TrailEntry, options?: { replace?: boolean }) => {
      // A trail entry the PR page left (UI4-4)
      if (entry.pr !== undefined) {
        void navigate({
          to: '/prs/$number',
          params: { number: String(entry.pr) },
          replace: options?.replace ?? false,
        })
        return
      }
      void navigate({
        to: '/code/$sha/$',
        params: { sha: entry.sha, _splat: entry.path },
        // The entry's own base (from a PR's diff, N21-8), else this file's for a jump within its commit
        search: entry.base ? { base: entry.base } : entry.sha === sha && base ? { base } : {},
        hash: lineHash(entry.line, entry.column),
        replace: options?.replace ?? false,
      })
    },
    [navigate, sha, base],
  )

  if (!SHA.test(sha)) {
    return <p className="code-error">Not a commit: a code link names a full 40-character commit.</p>
  }
  if (path === '' || path.split('/').includes('..')) {
    return <p className="code-error">Not a file in the repository.</p>
  }
  return (
    <CodeScreen
      sha={sha}
      path={path}
      line={line}
      column={column}
      base={base}
      onNavigate={onNavigate}
    />
  )
}
