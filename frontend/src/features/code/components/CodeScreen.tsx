import { lazy, Suspense, useCallback, useEffect, useState } from 'react'
import '../code.css'
import { IndexAgain } from '../../jobs/IndexAgain'
import { BUSY_TEXT, CodeError, useSourceFile } from '../api'
import { shortSha } from '../location'
import type { CodeAction } from '../monaco/navigation'
import { trail as appTrail, type Trail, type TrailEntry } from '../trail'
import type { CodePosition } from '../types'
import { useFollow } from '../useFollow'
import { IndexNotice } from './IndexNotice'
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
  /** How often the file is asked for again while its commit is being indexed. */
  indexPollMs?: number
}

/** A busy index is no answer about the file (FIX-20): it says so and offers to ask again. */
function Busy({ retry }: { retry: () => void }) {
  return (
    <div className="code-busy" role="status">
      <p>{BUSY_TEXT}</p>
      <button type="button" onClick={retry}>
        Try again
      </button>
    </div>
  )
}

/** The file's own problems, said plainly, when there is no file to show. */
function FileProblem({ error, retry }: { error: Error; retry: () => void }) {
  if (error instanceof CodeError && error.busy) return <Busy retry={retry} />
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
    <div className="code-error" role="alert">
      <p>{error.message}</p>
      <button type="button" onClick={retry}>
        Try again
      </button>
    </div>
  )
}

/**
 * Asking for a file shown already failed, on a window focus or a poll (wave M3b review, NX-1): the file stays, with
 * this over it. The content at a commit never changes, only its index state may be out of date.
 */
function RefreshProblem({ error, retry }: { error: Error; retry: () => void }) {
  if (error instanceof CodeError && error.busy) return <Busy retry={retry} />
  return (
    <div className="code-stale" role="alert">
      <p>
        Could not check the file again, so what it says about the index may be out of date. The file
        itself does not change at a commit.
      </p>
      <button type="button" onClick={retry}>
        Try again
      </button>
    </div>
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
  indexPollMs,
}: CodeScreenProps) {
  // Set once "Index again" queued a job here: the file is asked for again until its commit is ready (NX-3)
  const [reindexed, setReindexed] = useState<string>()
  const file = useSourceFile(sha, path, indexPollMs, reindexed === sha)
  const [target, setTarget] = useState<CodePosition | undefined>(
    line && column ? { sha, path, line, column } : undefined,
  )
  const [focus, setFocus] = useState<PanelFocus>()
  const [comparing, setComparing] = useState(false)
  // One more for every navigation, so the editor reveals the place even when the URL stays the same (UI4-3)
  const [reveal, setReveal] = useState(0)
  const { follow, cancel } = useFollow(setTarget)

  // Every place shown is on the trail. Arriving where the trail already is adds nothing
  useEffect(() => {
    store.visit({ sha, path, line })
  }, [store, sha, path, line])

  useEffect(() => setComparing(false), [sha, path])

  const go = useCallback(
    (entry: TrailEntry) => {
      store.visit(entry)
      setReveal((n) => n + 1)
      onNavigate(entry)
    },
    [store, onNavigate],
  )
  const goToTrailEntry = useCallback(
    (entry: TrailEntry) => {
      setReveal((n) => n + 1)
      onNavigate(entry, { replace: true })
    },
    [onNavigate],
  )

  const onAction = useCallback(
    (action: CodeAction, position: CodePosition) => {
      cancel()
      setTarget(position)
      setFocus((was) => ({ section: action, nonce: (was?.nonce ?? 0) + 1 }))
    },
    [cancel],
  )

  const retry = () => void file.refetch()
  // From the file whenever there is one: a failed ask for it again never takes it off the screen (NX-1)
  const { data } = file
  let main
  if (data === undefined) {
    main = file.isError ? (
      <FileProblem error={file.error} retry={retry} />
    ) : (
      <p className="code-loading">Loading the file...</p>
    )
  } else if (data.binary) {
    main = <p className="code-note">This is a binary file, so it is not shown.</p>
  } else if (data.tooLarge || data.content === undefined) {
    main = <p className="code-note">This file is over 4 MiB, so it is not shown.</p>
  } else {
    const content = data.content
    const index = data.index
    main = (
      <>
        {file.isError && <RefreshProblem error={file.error} retry={retry} />}
        {index && <IndexNotice index={index} />}
        {index?.state === 'FAILED' && (
          // A failed, cancelled or interrupted index of the commit (FIX-22, wave M3b review NX-3)
          <p className="code-index-again">
            <IndexAgain head={sha} onQueued={() => setReindexed(sha)} />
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
              reveal={reveal}
              onNavigate={go}
              onAction={onAction}
              onCursor={follow}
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
