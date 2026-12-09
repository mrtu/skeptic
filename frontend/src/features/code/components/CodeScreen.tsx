import { lazy, Suspense, useCallback, useEffect, useRef, useState } from 'react'
import '../code.css'
import { CodeError, useSourceFile } from '../api'
import { shortSha } from '../location'
import type { CodeAction } from '../monaco/navigation'
import { trail as appTrail, type Trail, type TrailEntry } from '../trail'
import type { CodePosition } from '../types'
import { SymbolPanel, type PanelFocus } from './SymbolPanel'
import { TrailBar } from './TrailBar'

// Monaco and its workers load with these lazy chunks, not with the entry bundle (U3-2)
const CodeEditor = lazy(() => import('./CodeEditor'))
const CompareEditor = lazy(() => import('./CompareEditor'))

export interface CodeScreenProps {
  sha: string
  path: string
  line?: number
  column?: number
  /** A commit to compare this file with, offered as "Compare with base" when given. */
  base?: string
  /** Shows another place. `replace` when the trail already holds it, so the browser history is not doubled. */
  onNavigate(location: TrailEntry, options?: { replace?: boolean }): void
  store?: Trail
}

/** How long the cursor rests before the symbol panel follows it. */
const FOLLOW_MS = 250

/** The file's own problems, said plainly, before any editor loads. */
function FileProblem({ error }: { error: Error }) {
  if (error instanceof CodeError && error.status === 404) {
    return (
      <p className="code-error" role="alert">
        This file is not available: the commit is not one a synced PR pinned, or the file does not
        exist at it.
      </p>
    )
  }
  if (error instanceof CodeError && error.status === 400) {
    return (
      <p className="code-error" role="alert">
        This path is not a file in the repository.
      </p>
    )
  }
  return (
    <p className="code-error" role="alert">
      {error.message}
    </p>
  )
}

/**
 * The Code screen (DESIGN §11.1): any file at a pinned commit, with code navigation, the trail and the symbol
 * panel. The route owns the URL, this screen tells it where to go.
 */
export function CodeScreen({
  sha,
  path,
  line,
  column,
  base,
  onNavigate,
  store = appTrail,
}: CodeScreenProps) {
  const file = useSourceFile(sha, path)
  const [target, setTarget] = useState<CodePosition | undefined>(
    line && column ? { sha, path, line, column } : undefined,
  )
  const [focus, setFocus] = useState<PanelFocus>()
  const [comparing, setComparing] = useState(false)
  const follow = useRef<ReturnType<typeof setTimeout>>(undefined)

  // Every place shown is on the trail. Arriving where the trail already is adds nothing
  useEffect(() => {
    store.visit({ sha, path, line })
  }, [store, sha, path, line])

  useEffect(() => () => clearTimeout(follow.current), [])
  useEffect(() => setComparing(false), [sha, path])

  const go = useCallback(
    (entry: TrailEntry) => {
      store.visit(entry)
      onNavigate(entry)
    },
    [store, onNavigate],
  )
  const goToTrailEntry = useCallback(
    (entry: TrailEntry) => onNavigate(entry, { replace: true }),
    [onNavigate],
  )

  const onAction = useCallback((action: CodeAction, position: CodePosition) => {
    clearTimeout(follow.current)
    setTarget(position)
    setFocus((was) => ({ section: action, nonce: (was?.nonce ?? 0) + 1 }))
  }, [])

  const onCursor = useCallback((position: CodePosition) => {
    clearTimeout(follow.current)
    follow.current = setTimeout(() => setTarget(position), FOLLOW_MS)
  }, [])

  let main
  if (file.isPending) {
    main = <p className="code-loading">Loading the file...</p>
  } else if (file.isError) {
    main = <FileProblem error={file.error} />
  } else if (file.data.binary) {
    main = <p className="code-note">This is a binary file, so it is not shown.</p>
  } else if (file.data.tooLarge || file.data.content === undefined) {
    main = <p className="code-note">This file is over 4 MiB, so it is not shown.</p>
  } else {
    const content = file.data.content
    main = (
      <>
        {file.data.indexed === false && (
          <p className="code-index-notice code-index-none" role="status">
            Commit {shortSha(sha)} is not indexed: the file shows, but code navigation has nothing
            to offer here.
          </p>
        )}
        <Suspense fallback={<p className="code-loading">Opening the editor...</p>}>
          {comparing && base ? (
            <CompareEditor base={base} sha={sha} path={path} content={content} />
          ) : (
            <CodeEditor
              sha={sha}
              path={path}
              content={content}
              line={line}
              column={column}
              onNavigate={go}
              onAction={onAction}
              onCursor={onCursor}
              onBack={() => {
                const entry = store.back()
                if (entry) goToTrailEntry(entry)
              }}
              onForward={() => {
                const entry = store.forward()
                if (entry) goToTrailEntry(entry)
              }}
              {...(base ? { onCompareWithBase: () => setComparing(true) } : {})}
            />
          )}
        </Suspense>
      </>
    )
  }

  return (
    <div className="code-screen">
      <header className="code-header">
        <h1 className="code-path" title={path}>
          {path}
        </h1>
        <span className="code-sha" title={sha}>
          at {shortSha(sha)}
        </span>
        {base && (
          <button type="button" aria-pressed={comparing} onClick={() => setComparing(!comparing)}>
            {comparing ? 'Back to the file' : `Compare with base ${shortSha(base)}`}
          </button>
        )}
      </header>
      <div className="code-layout">
        <TrailBar store={store} onGo={goToTrailEntry} />
        <div className="code-main">{main}</div>
        <SymbolPanel target={target} focus={focus} onNavigate={go} />
      </div>
    </div>
  )
}
