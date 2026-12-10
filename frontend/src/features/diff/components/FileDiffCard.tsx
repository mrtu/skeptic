import { lazy, Suspense, useEffect, useMemo, useRef, useState, type KeyboardEvent } from 'react'
import { useFileDiff } from '../api'
import { placeZones, type FindingSummary, type ZoneTarget } from '../model/zones'
import type { ChangedFile, DiffMode } from '../types'
import { useNearViewport } from '../useNearViewport'
import { codeHref } from '../../code/location'
import { useDiffActions } from './DiffActions'
import { LightDiff } from './LightDiff'
import { ZoneList } from './ZoneList'

// Monaco only loads when a file is focused
const FocusedDiff = lazy(() => import('./FocusedDiff'))

export const CHANGE_LABELS: Record<ChangedFile['change'], string> = {
  ADDED: 'added',
  MODIFIED: 'modified',
  DELETED: 'deleted',
  RENAMED: 'renamed',
  COPIED: 'copied',
}

interface FileDiffCardProps {
  pr: number
  head?: string
  mergeBase?: string
  file: ChangedFile
  targets: readonly ZoneTarget[]
  findings?: FindingSummary
  mode: DiffMode
  focused: boolean
  onFocus: (path: string | undefined) => void
  onViewed: (path: string, viewed: boolean) => void
}

/** Line height used to reserve space for a file that has not been mounted yet. */
const ESTIMATED_LINE_PX = 20

export function FileDiffCard({
  pr,
  head,
  mergeBase,
  file,
  targets,
  findings,
  mode,
  focused,
  onFocus,
  onViewed,
}: FileDiffCardProps) {
  const ref = useRef<HTMLElement>(null)
  const bodyRef = useRef<HTMLDivElement>(null)
  const shown = useRef(false)
  // The body's height when it last unmounted, so the page does not jump when it scrolls away
  const [reserved, setReserved] = useState<number>()
  const near = useNearViewport(ref, undefined, undefined, () => {
    const height = bodyRef.current?.offsetHeight ?? 0
    if (shown.current && height > 0) setReserved(height)
  })
  // Viewed files start collapsed, like GitHub. An explicit toggle wins while the head stays the same: a new
  // head may change the file, so it follows its viewed mark again (U3-5).
  const [openOverride, setOpenOverride] = useState<{ head?: string; open: boolean }>()
  const explicit = openOverride?.head === head ? openOverride?.open : undefined
  const open = focused || (explicit ?? !file.viewed)
  // The focused file keeps its editor wherever it scrolls. Any other body unmounts once far away (U3-1).
  const mounted = open && (near || focused)
  useEffect(() => {
    shown.current = mounted
  })
  const diff = useFileDiff(pr, head, file.path, mounted && !file.binary)
  const { navigateCode } = useDiffActions()
  const zones = useMemo(() => placeZones(diff.data?.hunks ?? [], targets), [diff.data, targets])
  const bodyId = `diff-body-${file.path}`

  const findingCount = findings?.count ?? file.findingCount ?? 0

  return (
    <section
      ref={ref}
      className={`file-diff${focused ? ' focused' : ''}${file.viewed ? ' viewed' : ''}`}
      data-path={file.path}
      aria-label={file.path}
    >
      <header
        className="file-diff-header"
        tabIndex={0}
        onKeyDown={(event) => headerKeys(event, file.path, focused, onFocus)}
      >
        <button
          type="button"
          className="file-diff-toggle"
          aria-expanded={open}
          aria-controls={bodyId}
          aria-label={open ? 'Collapse file' : 'Expand file'}
          onClick={() => setOpenOverride({ head, open: !open })}
          disabled={focused}
        >
          {open ? '▾' : '▸'}
        </button>
        <span className={`change-kind change-${file.change.toLowerCase()}`}>
          {CHANGE_LABELS[file.change]}
        </span>
        <span className="file-diff-path">
          {file.basePath && file.basePath !== file.path && (
            <span className="file-diff-base-path">{file.basePath} → </span>
          )}
          {file.path}
        </span>
        <span className="file-diff-stats">
          <span className="additions">+{file.additions}</span>{' '}
          <span className="deletions">-{file.deletions}</span>
        </span>
        {findingCount > 0 && (
          <span
            className={`finding-count severity-${(findings?.worst ?? 'NIT').toLowerCase()}`}
            title="Findings"
          >
            {findingCount} {findingCount === 1 ? 'finding' : 'findings'}
          </span>
        )}
        <button
          type="button"
          className="file-diff-focus"
          onClick={() => onFocus(focused ? undefined : file.path)}
          disabled={file.binary}
        >
          {focused ? 'Close editor' : 'Open in editor'}
        </button>
        {head && file.change !== 'DELETED' && (
          // The file at the head on the code screen, which offers "Compare with base" (UI4-5). A plain click goes
          // through the page, so the trail keeps the PR and Back returns to it (N21-8). A modified one opens a tab
          <a
            className="file-diff-code"
            href={codeHref({ sha: head, path: file.path }, mergeBase)}
            onClick={(event) => {
              if (!navigateCode || event.button !== 0) return
              if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return
              event.preventDefault()
              navigateCode({
                sha: head,
                path: file.path,
                ...(mergeBase ? { base: mergeBase } : {}),
              })
            }}
          >
            View the file
          </a>
        )}
        <label className="file-diff-viewed">
          <input
            type="checkbox"
            checked={file.viewed}
            onChange={(event) => onViewed(file.path, event.target.checked)}
          />{' '}
          Viewed
        </label>
      </header>
      <div
        ref={bodyRef}
        id={bodyId}
        className="file-diff-body"
        hidden={!open}
        style={
          open && !mounted
            ? { minHeight: `${reserved ?? estimateLines(file) * ESTIMATED_LINE_PX}px` }
            : undefined
        }
      >
        {mounted && (
          <FileBody
            onFocus={() => onFocus(file.path)}
            pr={pr}
            head={head}
            mergeBase={mergeBase}
            file={file}
            diff={diff}
            zones={zones}
            mode={mode}
            focused={focused}
          />
        )}
      </div>
    </section>
  )
}

function FileBody({
  pr,
  head,
  mergeBase,
  file,
  diff,
  zones,
  mode,
  focused,
  onFocus,
}: {
  onFocus: () => void
  pr: number
  head?: string
  mergeBase?: string
  file: ChangedFile
  diff: ReturnType<typeof useFileDiff>
  zones: ReturnType<typeof placeZones>
  mode: DiffMode
  focused: boolean
}) {
  if (file.binary) return <p className="diff-note">Binary file not shown</p>
  if (diff.isError) return <p className="diff-error">Could not load the diff</p>
  if (!diff.data) return <p className="diff-note">Loading diff...</p>
  return (
    <>
      {zones.unplaced.length > 0 && (
        <div className="file-diff-unplaced">
          <p className="diff-note">Outside the changed lines</p>
          <ZoneList items={zones.unplaced} />
        </div>
      )}
      {focused ? (
        <Suspense fallback={<p className="diff-note">Opening the editor...</p>}>
          <FocusedDiff
            pr={pr}
            head={head}
            mergeBase={mergeBase}
            diff={diff.data}
            zones={zones}
            mode={mode}
          />
        </Suspense>
      ) : diff.data.tooLarge ? (
        <div className="diff-large">
          <p className="diff-note">Large diff not rendered</p>
          <p className="diff-note">
            The app does not send diffs this large. The editor reads the whole file.
          </p>
          <button type="button" onClick={onFocus}>
            Show in the editor
          </button>
        </div>
      ) : diff.data.hunks.length === 0 ? (
        <p className="diff-note">No changed lines</p>
      ) : (
        <LightDiff hunks={diff.data.hunks} zones={zones} mode={mode} />
      )}
    </>
  )
}

function estimateLines(file: ChangedFile): number {
  return Math.min(400, file.additions + file.deletions + 6)
}

/** Enter focuses the file, Escape closes the editor, arrows move between file headers. */
function headerKeys(
  event: KeyboardEvent<HTMLElement>,
  path: string,
  focused: boolean,
  onFocus: (path: string | undefined) => void,
) {
  if (event.target !== event.currentTarget) return
  if (event.key === 'Enter') {
    event.preventDefault()
    onFocus(path)
  } else if (event.key === 'Escape' && focused) {
    event.preventDefault()
    onFocus(undefined)
  } else if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
    event.preventDefault()
    const headers = [...document.querySelectorAll<HTMLElement>('.file-diff-header')]
    const index = headers.indexOf(event.currentTarget)
    headers[index + (event.key === 'ArrowDown' ? 1 : -1)]?.focus()
  }
}
