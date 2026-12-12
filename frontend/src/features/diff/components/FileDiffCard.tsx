import {
  lazy,
  Suspense,
  useCallback,
  useEffect,
  useMemo,
  useRef,
  useState,
  type KeyboardEvent,
} from 'react'
import { Badge, Button, buttonClass, Icon, IconButton, Tooltip, type BadgeTone } from '../../../ui'
import { revealBidi } from '../../review/markdown'
import {
  AnnotationRows,
  GutterMark,
  markLabel,
  type FileAnnotations,
  type KindCount,
} from '../../annotations'
import { useFileDiff } from '../api'
import type { HighlightStatus } from '../highlight/types'
import { editorZones } from '../model/placements'
import { placeZones, slotKey, type PlacedZones } from '../model/zones'
import type { ChangedFile, DiffMode, Side } from '../types'
import { useNearViewport } from '../useNearViewport'
import { codeHref } from '../../code/location'
import { useDiffActions } from './DiffActions'
import { LightDiff } from './LightDiff'
import { ZoneList } from './ZoneList'
import type { ZoneItem } from '../model/zones'

// Monaco only loads when a file is focused
const FocusedDiff = lazy(() => import('./FocusedDiff'))

export const CHANGE_LABELS: Record<ChangedFile['change'], string> = {
  ADDED: 'added',
  MODIFIED: 'modified',
  DELETED: 'deleted',
  RENAMED: 'renamed',
  COPIED: 'copied',
}

const CHANGE_TONES: Record<ChangedFile['change'], BadgeTone> = {
  ADDED: 'success',
  MODIFIED: 'attention',
  DELETED: 'danger',
  RENAMED: 'accent',
  COPIED: 'accent',
}

type FindingSummary = Required<Pick<KindCount, 'count' | 'worst'>>

const SEVERITY_TONES: Record<FindingSummary['worst'], BadgeTone> = {
  BLOCKER: 'danger',
  WARNING: 'attention',
  SUGGESTION: 'accent',
  NIT: 'neutral',
}

interface FileDiffCardProps {
  pr: number
  head?: string
  mergeBase?: string
  file: ChangedFile
  /** The file's annotations under the filter (REF-3): lines, lost ones and whole-file ones. */
  annotations: FileAnnotations
  /** The file's findings badge: how many, the worst severity. Absent until the annotations load. */
  findings?: KindCount
  mode: DiffMode
  focused: boolean
  onFocus: (path: string | undefined) => void
  onViewed: (path: string, viewed: boolean) => void
  /** Changes when the workspace jumps here: the file opens, even when it was viewed and collapsed. */
  openNonce?: number
  /** The lines the workspace jumped to: the light diff shows them even inside a collapsed run of unchanged lines. */
  revealLines?: { side: Side; start: number; end: number }
}

/**
 * Fired on the card's `section` once its body has mounted and laid out its zones (light diff rows, or the editor's
 * view zones), and again whenever it does so anew. The card's `data-ready` says the same while it holds. A reveal
 * waits for it rather than for a fixed time (FIX-31).
 */
export const FILE_READY_EVENT = 'skeptic:file-ready'

/** The most revealed lines kept out of a collapsed run: an anchor longer than this shows its end only. */
const MAX_PINNED_LINES = 200

/** Line height used to reserve space for a file that has not been mounted yet. */
const ESTIMATED_LINE_PX = 20

export function FileDiffCard({
  pr,
  head,
  mergeBase,
  file,
  annotations,
  findings,
  mode,
  focused,
  onFocus,
  onViewed,
  openNonce,
  revealLines,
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
  // A jump to this file opens it (P9)
  useEffect(() => {
    if (openNonce !== undefined) setOpenOverride({ head, open: true })
    // Only a new jump: the head is read as it is then
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [openNonce])
  const explicit = openOverride?.head === head ? openOverride?.open : undefined
  const open = focused || (explicit ?? !file.viewed)
  // The focused file keeps its editor wherever it scrolls. Any other body unmounts once far away (U3-1).
  const mounted = open && (near || focused)
  useEffect(() => {
    shown.current = mounted
  })
  const diff = useFileDiff(pr, head, file.path, mounted && !file.binary)
  const { navigateCode } = useDiffActions()
  const zones = useMemo(
    () => placeZones(diff.data?.hunks ?? [], annotations),
    [diff.data, annotations],
  )
  // How far the light diff's colours are: a file too large to colour says so in its header (UX-14)
  const [highlight, setHighlight] = useState<HighlightStatus>()
  const onHighlightStatus = useCallback((status: HighlightStatus) => setHighlight(status), [])
  const lightZones = useMemo(() => pinLines(zones, revealLines), [zones, revealLines])

  // Whether the body has mounted and laid out its zones, said to the workspace (FIX-31). The light diff renders its
  // zones with its rows. The editor adds its view zones once Monaco has loaded and mounted, which on a cold chunk
  // or a large file takes a while: it is ready when every zone host it is given holds its zone
  const expectedHosts = useMemo(
    () => (focused && diff.data ? editorZones(zones.bySlot, mode, diff.data.hunks).length : 0),
    [focused, diff.data, zones, mode],
  )
  const hasData = diff.data !== undefined
  // The layout a readiness was measured for: a change (the editor opening, the body unmounting) makes it stale in
  // the same render, so a jump never reads the light diff's readiness as the editor's
  const layout = `${mounted}:${focused}:${mode}:${hasData}:${diff.isError}:${expectedHosts}`
  const [readyFor, setReadyFor] = useState<string>()
  const ready = readyFor === layout
  useEffect(() => {
    const body = bodyRef.current
    const laidOut = () => {
      if (!mounted || !body) return false
      if (file.binary || diff.isError) return true
      if (!hasData) return false
      if (!focused || expectedHosts === 0) return true
      const filled = [...body.querySelectorAll('.diff-zone-host')].filter(
        (host) => host.querySelector('[data-zone]') !== null,
      )
      return filled.length >= expectedHosts || body.querySelector('.diff-error') !== null
    }
    const measure = () => setReadyFor(laidOut() ? layout : undefined)
    measure()
    if (!mounted || !body || !focused) return
    const observer = new MutationObserver(measure)
    observer.observe(body, { childList: true, subtree: true })
    return () => observer.disconnect()
  }, [layout, mounted, focused, hasData, diff.isError, file.binary, expectedHosts])
  // Said again for each jump here, so a jump to a card laid out before it still hears from it
  useEffect(() => {
    if (ready) ref.current?.dispatchEvent(new CustomEvent(FILE_READY_EVENT))
  }, [ready, zones, openNonce])
  const bodyId = `diff-body-${file.path}`

  const findingCount = findings?.count ?? file.findingCount ?? 0
  const path = revealBidi(file.path)

  return (
    <section
      ref={ref}
      className={`file-diff${focused ? ' focused' : ''}${file.viewed ? ' viewed' : ''}`}
      data-path={file.path}
      data-binary={file.binary ? 'true' : undefined}
      data-ready={ready ? 'true' : undefined}
      data-reveal-nonce={openNonce}
      aria-label={file.path}
    >
      <header
        className="file-diff-header"
        tabIndex={0}
        onKeyDown={(event) => headerKeys(event, file.path, focused, onFocus)}
      >
        <IconButton
          size="sm"
          className="file-diff-toggle"
          icon={open ? 'chevron-down' : 'chevron-right'}
          aria-expanded={open}
          aria-controls={bodyId}
          label={open ? 'Collapse file' : 'Expand file'}
          onClick={() => setOpenOverride({ head, open: !open })}
          disabled={focused}
        />
        <Badge tone={CHANGE_TONES[file.change]} className="change-kind">
          {CHANGE_LABELS[file.change]}
        </Badge>
        <span className="file-diff-path">
          {file.basePath && file.basePath !== file.path && (
            <span className="file-diff-base-path">{revealBidi(file.basePath)} → </span>
          )}
          {path}
        </span>
        <span className="file-diff-stats">
          <span className="additions">+{file.additions}</span>{' '}
          <span className="deletions">-{file.deletions}</span>
        </span>
        {highlight === 'large' && mounted && !focused && (
          <Tooltip content="Over 512 KiB or 20,000 lines, so the diff shows it plain">
            <span className="light-diff-plain-note" tabIndex={0}>
              Not coloured: too large
            </span>
          </Tooltip>
        )}
        {findingCount > 0 && (
          <Badge
            tone={SEVERITY_TONES[findings?.worst ?? 'NIT']}
            className="finding-count"
            tooltip={`${findingCount} ${findingCount === 1 ? 'finding' : 'findings'} in this file`}
          >
            {findingCount} {findingCount === 1 ? 'finding' : 'findings'}
          </Badge>
        )}
        <span className="file-diff-actions">
          <IconButton
            size="sm"
            className="file-diff-focus"
            icon={focused ? 'x' : 'code'}
            label={focused ? 'Close editor' : 'Open in editor'}
            onClick={() => onFocus(focused ? undefined : file.path)}
            disabled={file.binary}
          />
          {head && file.change !== 'DELETED' && (
            // The file at the head on the code screen, which offers "Compare with base" (UI4-5). A plain click goes
            // through the page, so the trail keeps the PR and Back returns to it (N21-8). A modified one opens a tab
            <Tooltip content="View the file">
              <a
                className={buttonClass('invisible', 'sm', 'sk-icon-button file-diff-code')}
                aria-label="View the file"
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
                <Icon name="file" size={12} />
              </a>
            </Tooltip>
          )}
          <label className="file-diff-viewed">
            <input
              type="checkbox"
              checked={file.viewed}
              onChange={(event) => onViewed(file.path, event.target.checked)}
            />{' '}
            Viewed
          </label>
        </span>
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
            lightZones={lightZones}
            mode={mode}
            focused={focused}
            onHighlightStatus={onHighlightStatus}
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
  lightZones,
  mode,
  focused,
  onFocus,
  onHighlightStatus,
}: {
  onFocus: () => void
  onHighlightStatus: (status: HighlightStatus) => void
  pr: number
  head?: string
  mergeBase?: string
  file: ChangedFile
  diff: ReturnType<typeof useFileDiff>
  zones: PlacedZones
  /** The zones with the revealed lines pinned, for the light diff only: the editor would add empty view zones. */
  lightZones: PlacedZones
  mode: DiffMode
  focused: boolean
}) {
  const { flash } = useDiffActions()
  const flashHere = flash?.path === file.path ? flash : undefined
  if (file.binary) return <p className="diff-note">Binary file not shown</p>
  if (diff.isError) return <p className="diff-error">Could not load the diff</p>
  if (!diff.data) return <p className="diff-note">Loading diff...</p>
  return (
    <>
      {zones.lost.length > 0 && (
        // Q3: a zone whose lines are gone at the head sits above the file, labelled lost, until the next review
        <div className="ann-lost-list">
          <p className="diff-note">Lost at this head: the lines are gone</p>
          <ZoneList items={zones.lost} />
        </div>
      )}
      {zones.file.length > 0 && <FileMarks items={zones.file} />}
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
            flash={flashHere}
          />
        </Suspense>
      ) : diff.data.tooLarge ? (
        <div className="diff-large">
          <p className="diff-note">Large diff not rendered</p>
          <p className="diff-note">
            The app does not send diffs this large. The editor reads the whole file.
          </p>
          <Button size="sm" onClick={onFocus}>
            Show in the editor
          </Button>
        </div>
      ) : diff.data.hunks.length === 0 ? (
        <p className="diff-note">No changed lines</p>
      ) : (
        <LightDiff
          hunks={diff.data.hunks}
          zones={lightZones}
          mode={mode}
          flash={flashHere}
          onHighlightStatus={onHighlightStatus}
        />
      )}
    </>
  )
}

/** Annotations on the whole file, with no lines (a signal on a file): a mark above the hunks that opens their rows. */
function FileMarks({ items }: { items: ZoneItem[] }) {
  const [open, setOpen] = useState(false)
  return (
    <div className="ann-file-marks">
      <span className="diff-note">
        <GutterMark items={items} open={open} onToggle={() => setOpen(!open)} /> On the whole file
      </span>
      {open && <AnnotationRows items={items} label={markLabel(items)} />}
    </div>
  )
}

/**
 * The zones with an empty slot on each revealed line that has none, so the light diff, which never hides a line
 * that holds a zone, shows them even inside a collapsed run of unchanged lines (FIX-31). An empty slot draws no row.
 */
function pinLines(
  zones: PlacedZones,
  lines: { side: Side; start: number; end: number } | undefined,
): PlacedZones {
  if (!lines) return zones
  const bySlot = new Map(zones.bySlot)
  const from = Math.max(lines.start, lines.end - MAX_PINNED_LINES + 1)
  for (let line = from; line <= lines.end; line++) {
    const key = slotKey(lines.side, line)
    if (!bySlot.has(key)) bySlot.set(key, [])
  }
  return { ...zones, bySlot }
}

/**
 * A closed body's height in lines before it mounts: the changed lines, and for each hunk its header and up to six
 * lines of context, about one hunk for every dozen changed lines (U8-1).
 */
function estimateLines(file: ChangedFile): number {
  const changed = file.additions + file.deletions
  const hunks = Math.max(1, Math.ceil(changed / 12))
  return Math.min(400, changed + hunks * 7)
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
