import { useCallback, useMemo, useState, type ReactNode } from 'react'
import {
  ProblemError,
  usePrFiles,
  usePrFindings,
  usePrHints,
  usePrThreads,
  useSetViewed,
} from '../api'
import { buildTree, filesInTreeOrder } from '../model/tree'
import { findingSummaryByPath, targetsForPath, type ZoneTarget } from '../model/zones'
import type { DiffMode } from '../types'
import { DiffActionsContext, type DiffActions } from './DiffActions'
import { FileDiffCard } from './FileDiffCard'
import { FileTree } from './FileTree'
import '../diff.css'

export interface DiffWorkspaceProps {
  pr: number
  /** The head to show. Absent means the latest synced head. */
  head?: string
  mergeBase?: string
  selectedFindingKey?: string
  onOpenFinding: (key: string) => void
  /** Shown in the sidebar under the file tree. */
  sidebar?: ReactNode
  /** Code navigation from the focused file (UI-4): the code screen, the symbol panel and the add-finding form. */
  code?: Pick<DiffActions, 'navigateCode' | 'showSymbol' | 'followCursor' | 'addFinding'>
}

const NO_TARGETS: readonly ZoneTarget[] = []

/**
 * The PR workspace diff (DESIGN §11.2): a file tree beside every changed file stacked like GitHub,
 * with findings, hints and review threads under their lines.
 */
export function DiffWorkspace({
  pr,
  head,
  mergeBase,
  selectedFindingKey,
  onOpenFinding,
  sidebar,
  code,
}: DiffWorkspaceProps) {
  const files = usePrFiles(pr, head)
  const findings = usePrFindings(pr)
  const hints = usePrHints(pr, head)
  const threads = usePrThreads(pr, head)
  const setViewed = useSetViewed(pr, head)
  const [mode, setMode] = useState<DiffMode>('unified')
  const [focusedPath, setFocusedPath] = useState<string>()

  const tree = useMemo(() => buildTree(files.data ?? []), [files.data])
  const ordered = useMemo(() => filesInTreeOrder(tree), [tree])
  const summaries = useMemo(() => findingSummaryByPath(findings.data ?? []), [findings.data])
  const targets = useMemo(() => {
    const byPath = new Map<string, readonly ZoneTarget[]>()
    for (const file of ordered) {
      byPath.set(
        file.path,
        targetsForPath(file.path, findings.data ?? [], hints.data ?? [], threads.data ?? []),
      )
    }
    return byPath
  }, [ordered, findings.data, hints.data, threads.data])

  const actions = useMemo<DiffActions>(
    () => ({ selectedFindingKey, openFinding: onOpenFinding, ...code }),
    [selectedFindingKey, onOpenFinding, code],
  )

  const markViewed = setViewed.mutate
  const onViewed = useCallback(
    (path: string, viewed: boolean) => markViewed({ path, viewed }),
    [markViewed],
  )

  const selectFile = (path: string) => {
    setFocusedPath(path)
    const card = [...document.querySelectorAll<HTMLElement>('.file-diff')].find(
      (element) => element.dataset.path === path,
    )
    card?.scrollIntoView?.({ block: 'start' })
  }

  if (files.isPending) return <div className="diff-note">Loading files...</div>
  if (files.isError) {
    const problem = files.error instanceof ProblemError ? files.error : undefined
    if (problem?.code === 'DIFF_UNAVAILABLE') {
      // A-2: git can't give this head's diff, most often because it is over 16 MiB
      return (
        <div className="diff-error" role="alert">
          <strong>This PR&apos;s diff can&apos;t be shown.</strong> Git could not produce it: it is
          over 16 MiB, or git timed out or failed. The app asks git again in ten minutes.
          {problem.errors.length > 0 && (
            <ul aria-label="Why">
              {problem.errors.map((e, i) => (
                <li key={i}>{e}</li>
              ))}
            </ul>
          )}
        </div>
      )
    }
    return <div className="diff-error">Could not load the changed files</div>
  }

  const viewedCount = ordered.filter((file) => file.viewed).length
  const unavailable = [
    findings.isError && 'findings',
    hints.isError && 'hints',
    threads.isError && 'review threads',
  ].filter(Boolean)

  return (
    <DiffActionsContext.Provider value={actions}>
      <div className="diff-workspace">
        <aside className="diff-sidebar">
          <FileTree
            nodes={tree}
            findings={summaries}
            focusedPath={focusedPath}
            onSelect={selectFile}
          />
          {sidebar}
        </aside>
        <div className="diff-stack">
          <div className="diff-toolbar">
            <span className="diff-progress">
              {viewedCount} of {ordered.length} files viewed
            </span>
            <div className="diff-mode" role="group" aria-label="Diff layout">
              <button
                type="button"
                aria-pressed={mode === 'unified'}
                onClick={() => setMode('unified')}
              >
                Unified
              </button>
              <button
                type="button"
                aria-pressed={mode === 'split'}
                onClick={() => setMode('split')}
              >
                Split
              </button>
            </div>
          </div>
          {unavailable.length > 0 && (
            <p className="diff-error" role="status">
              Could not load the {unavailable.join(' and ')}. The diff is shown without them.
            </p>
          )}
          {setViewed.isError && (
            <p className="diff-error" role="status">
              Could not save the viewed state
            </p>
          )}
          {ordered.length === 0 && <p className="diff-note">No changed files</p>}
          {ordered.map((file) => (
            <FileDiffCard
              key={file.path}
              pr={pr}
              head={head}
              mergeBase={mergeBase}
              file={file}
              targets={targets.get(file.path) ?? NO_TARGETS}
              findings={summaries.get(file.path)}
              mode={mode}
              focused={focusedPath === file.path}
              onFocus={setFocusedPath}
              onViewed={onViewed}
            />
          ))}
        </div>
      </div>
    </DiffActionsContext.Provider>
  )
}
