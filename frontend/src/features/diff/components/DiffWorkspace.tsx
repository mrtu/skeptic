import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { Button } from '../../../ui'
import {
  ProblemError,
  usePrFiles,
  usePrFindings,
  usePrHints,
  usePrThreads,
  useSetViewed,
} from '../api'
import {
  AnnotationActionsContext,
  AnnotationFilterControl,
  AnnotationStatus,
  annotationsByPath,
  annotationsOfFile,
  badgesByPath,
  DEFAULT_FILTER,
  findingsNotOnPage,
  useAnnotationPage,
  type AnnotationActions,
  type AnnotationFilter,
} from '../../annotations'
import { buildTree, filesInTreeOrder } from '../model/tree'
import type { DiffMode } from '../types'
import {
  DiffActionsContext,
  FLASH_MS,
  type DiffActions,
  type FlashTarget,
  type RevealRequest,
  type SelectionSource,
} from './DiffActions'
import { FILE_READY_EVENT, FileDiffCard } from './FileDiffCard'
import '../diff.css'

export interface DiffWorkspaceProps {
  pr: number
  /** The head to show. Absent means the latest synced head. */
  head?: string
  mergeBase?: string
  selectedFindingKey?: string
  onOpenFinding: (key: string, from?: SelectionSource) => void
  /** Code navigation from the focused file (UI-4): the code screen, the symbol panel and the add-finding form. */
  code?: Pick<DiffActions, 'navigateCode' | 'showSymbol' | 'followCursor' | 'addFinding'>
  /** Scrolling selects the topmost file shown (P9): called when it changes. */
  onActiveChange?: (path: string) => void
  /** Where to go: a file, and a zone in it. A new nonce goes again. */
  reveal?: RevealRequest
  /** Tells the page a zone could not be shown, for a finding whose anchor this diff does not show. */
  onRevealMissed?: (request: RevealRequest) => void
  /** Controls at the start of the toolbar, such as the pane toggles. */
  toolbarStart?: ReactNode
  /**
   * The annotation filter (REF-3), kept by the page in its URL. Without it the diff keeps its own, from the defaults.
   */
  annotationFilter?: AnnotationFilter
  onAnnotationFilter?: (filter: AnnotationFilter) => void
}

/** Lookups of the kind endpoints' objects by id, for zones that show a finding's body or a thread's comments. */
function byId<T>(items: readonly T[] | undefined, id: (item: T) => string): Map<string, T> {
  return new Map((items ?? []).map((item) => [id(item), item]))
}
const NO_ANNOTATIONS = { lines: [], lost: [], file: [] }

/**
 * How long a jump waits for a file that never reports it has laid out its zones, before it says the zone could not
 * be shown. A file that reports it is waited for however long it takes (FIX-31): this only ends a jump that is stuck.
 */
const ZONE_SAFETY_MS = 60_000
/** How long a file jump keeps re-scrolling while the cards above it mount and grow (U8-1). */
const SETTLE_MS = 3000
/** Polls with the card where it was before it counts as settled. */
const SETTLED_POLLS = 3

/** The diff's file card for a path. Paths are untrusted, so they are compared, never put in a selector. */
export /**
 * Keeps a card where a jump put it while the files above it mount and grow from their placeholders (wave UXb
 * review, U8-1): whenever it has moved, it is scrolled to again, until it stays put for a few polls. The browser's
 * scroll anchoring may move the pane meanwhile, so only the user's own input (wheel, touch, keys, a press on the
 * scrollbar) ends it early. Returns the cleanup.
 */
function settleOn(
  container: HTMLElement | null,
  card: HTMLElement,
  block: ScrollLogicalPosition = 'start',
): () => void {
  const topOf = () =>
    card.getBoundingClientRect().top - (container?.getBoundingClientRect().top ?? 0)
  let last = topOf()
  let still = 0
  const started = Date.now()
  const timer = setInterval(() => {
    const top = topOf()
    if (Math.abs(top - last) < 1) {
      still++
      if (still >= SETTLED_POLLS || Date.now() - started > SETTLE_MS) stop()
      return
    }
    still = 0
    if (Date.now() - started > SETTLE_MS) return stop()
    card.scrollIntoView?.({ block })
    last = topOf()
  }, 50)
  const events = ['wheel', 'touchstart', 'keydown', 'pointerdown'] as const
  function stop() {
    clearInterval(timer)
    for (const type of events) container?.removeEventListener(type, stop)
  }
  for (const type of events) container?.addEventListener(type, stop, { passive: true })
  return stop
}

function cardOf(root: ParentNode | null, path: string): HTMLElement | undefined {
  if (!root) return undefined
  return [...root.querySelectorAll<HTMLElement>('section.file-diff')].find(
    (card) => card.dataset.path === path,
  )
}

/** The user's own input in the diff, which ends a jump still waiting for its file (wave THR review, F31-2). */
const USER_INPUT = ['wheel', 'touchstart', 'keydown', 'pointerdown'] as const

/** How long a jump waits for an editor zone it found to get a box, revealing its lines meanwhile (F31-1). */
const NO_BOX_MS = 3000

/**
 * Whether a zone has a box on screen. Monaco keeps a view zone's node with `display: none` and no height while its
 * line is in a hidden unchanged region or outside what the editor renders: such a zone is no landing (wave THR
 * review, F31-1).
 */
function boxed(zone: HTMLElement): boolean {
  const host = zone.closest<HTMLElement>('.diff-zone-host')
  return !host || (host.style.display !== 'none' && host.style.height !== '0px')
}

/** The first of the lines a jump flashes, once the card shows them. */
function flashedIn(card: HTMLElement): HTMLElement | undefined {
  return card.querySelector<HTMLElement>('.light-diff-line.flash') ?? undefined
}

function zoneIn(card: HTMLElement, zone: string): HTMLElement | undefined {
  return [...card.querySelectorAll<HTMLElement>('[data-zone]')].find(
    (el) => el.dataset.zone === zone,
  )
}

/**
 * The PR's stacked diff (DESIGN §11.2, the centre pane of UX §1.1): every changed file stacked like GitHub, in the
 * tree's order, with findings, hints and review threads under their lines. It is its own scroll container: the file
 * at its top is reported as the active one, and a reveal request scrolls to a file or a zone and flashes the lines.
 */
export function DiffWorkspace({
  pr,
  head,
  mergeBase,
  selectedFindingKey,
  onOpenFinding,
  code,
  onActiveChange,
  reveal,
  onRevealMissed,
  toolbarStart,
  annotationFilter,
  onAnnotationFilter,
}: DiffWorkspaceProps) {
  const files = usePrFiles(pr, head)
  // The annotation page places every zone and mark (REF-3). The kind endpoints give the zones their full text
  const annotations = useAnnotationPage(pr, head)
  const findings = usePrFindings(pr)
  const hints = usePrHints(pr, head)
  const threads = usePrThreads(pr, head)
  const [ownFilter, setOwnFilter] = useState<AnnotationFilter>(DEFAULT_FILTER)
  const filter = annotationFilter ?? ownFilter
  const setFilter = onAnnotationFilter ?? setOwnFilter
  const setViewed = useSetViewed(pr, head)
  const [mode, setMode] = useState<DiffMode>('unified')
  const [focusedPath, setFocusedPath] = useState<string>()
  const [flash, setFlash] = useState<FlashTarget>()
  const [opened, setOpened] = useState<{
    path: string
    nonce: number
    lines?: RevealRequest['lines']
  }>()
  const root = useRef<HTMLDivElement>(null)

  const ordered = useMemo(() => filesInTreeOrder(buildTree(files.data ?? [])), [files.data])
  // The page's items, and any finding /findings has that the page does not carry yet (one just added)
  const items = useMemo(
    () =>
      annotations.page
        ? [...annotations.page.items, ...findingsNotOnPage(annotations.page, findings.data, head)]
        : undefined,
    [annotations.page, findings.data, head],
  )
  const badges = useMemo(() => badgesByPath(items ?? [], filter), [items, filter])
  const placed = useMemo(() => {
    const byPath = annotationsByPath(items ?? [], filter)
    return new Map(
      ordered.map((file) => [file.path, annotationsOfFile(byPath, file.path, file.basePath)]),
    )
  }, [items, filter, ordered])

  const actions = useMemo<DiffActions>(
    () => ({ selectedFindingKey, openFinding: onOpenFinding, flash, ...code }),
    [selectedFindingKey, onOpenFinding, flash, code],
  )
  const owners = useMemo<AnnotationActions>(
    () => ({
      ...(selectedFindingKey ? { selectedFindingKey } : {}),
      openFinding: onOpenFinding,
      findings: byId(findings.data, (f) => f.key),
      hints: byId(hints.data, (h) => h.id),
      threads: byId(threads.data, (t) => t.id),
    }),
    [selectedFindingKey, onOpenFinding, findings.data, hints.data, threads.data],
  )

  const markViewed = setViewed.mutate
  const onViewed = useCallback(
    (path: string, viewed: boolean) => markViewed({ path, viewed }),
    [markViewed],
  )

  // Scrolling selects the topmost file shown (P9): an observer on the cards, in a band under the toolbar
  const activeChange = useRef(onActiveChange)
  useEffect(() => {
    activeChange.current = onActiveChange
  })
  const orderKey = ordered.map((f) => f.path).join('\n')
  useEffect(() => {
    const container = root.current
    if (!container || typeof IntersectionObserver === 'undefined') return
    const paths = orderKey === '' ? [] : orderKey.split('\n')
    const shown = new Set<string>()
    let last: string | undefined
    const observer = new IntersectionObserver(
      (entries) => {
        for (const entry of entries) {
          const path = (entry.target as HTMLElement).dataset.path
          if (path === undefined) continue
          if (entry.isIntersecting) shown.add(path)
          else shown.delete(path)
        }
        const top = paths.find((path) => shown.has(path))
        if (top !== undefined && top !== last) {
          last = top
          activeChange.current?.(top)
        }
      },
      { root: container, rootMargin: '-48px 0px -70% 0px' },
    )
    container.querySelectorAll('section.file-diff').forEach((card) => observer.observe(card))
    return () => observer.disconnect()
  }, [orderKey])

  // A reveal: open the file, scroll to it, then to the zone once the file has mounted, and flash its lines
  const missed = useRef(onRevealMissed)
  useEffect(() => {
    missed.current = onRevealMissed
  })
  const nonce = reveal?.nonce
  // A jump to a zone waits for the annotation page too: without it a file shows none of its zones
  const zonesKnown = !annotations.isPending && !findings.isPending
  const loaded = files.data !== undefined && (reveal?.zone === undefined || zonesKnown)
  useEffect(() => {
    if (!reveal || !loaded) return
    const card = cardOf(root.current, reveal.path)
    if (!card) {
      missed.current?.(reveal)
      return
    }
    setOpened({
      path: reveal.path,
      nonce: reveal.nonce,
      ...(reveal.lines ? { lines: reveal.lines } : {}),
    })
    if (reveal.focus && card.dataset.binary !== 'true') setFocusedPath(reveal.path)
    card.scrollIntoView?.({ block: 'start' })
    if (!reveal.zone && !reveal.lines) {
      card.querySelector<HTMLElement>('.file-diff-header')?.focus({ preventScroll: true })
      return settleOn(root.current, card)
    }
    // To a zone: keep the card in view while it mounts, and look for the zone each time the card says it has laid
    // its zones out. Only a card laid out without the zone, or one stuck past the safety time, is a miss (FIX-31).
    // Lines with no zone (a proposal's evidence, a move's target) are flashed and looked for the same way, and a card
    // that shows them nowhere still shows the file, which is no miss (wave THR review, T6-4)
    const zone = reveal.zone
    const byLines = zone === undefined
    let stopSettle = settleOn(root.current, card)
    let flashTimer: ReturnType<typeof setTimeout> | undefined
    let done = false
    const container = root.current
    // The user's own wheel, key or press in the diff ends the wait: the diff never pulls the pane back, nor says
    // "could not be shown" a minute later (F31-2)
    const userMoved = () => {
      if (done) return
      finish()
      stopSettle()
      if (byLines) fade()
    }
    // The flash ends a moment after the lines are shown, or the jump ends
    const fade = () => {
      flashTimer = setTimeout(() => setFlash(undefined), FLASH_MS)
    }
    const finish = () => {
      done = true
      card.removeEventListener(FILE_READY_EVENT, look)
      for (const type of USER_INPUT) container?.removeEventListener(type, userMoved)
      clearTimeout(safety)
      clearTimeout(retry)
    }
    const land = (found: HTMLElement) => {
      finish()
      stopSettle()
      found.scrollIntoView?.({ block: 'center' })
      // The files above may still grow: the zone is kept in view until they settle, as a file is
      stopSettle = settleOn(root.current, found, 'center')
      if (reveal.lines && !byLines)
        setFlash({ path: reveal.path, ...reveal.lines, nonce: reveal.nonce })
      if (reveal.lines) fade()
    }
    const miss = () => {
      finish()
      if (byLines) fade()
      else missed.current?.(reveal)
    }
    // Lines with no zone are found by their flash, which marks them from the start
    if (byLines && reveal.lines)
      setFlash({ path: reveal.path, ...reveal.lines, nonce: reveal.nonce })
    const target = () => (zone === undefined ? flashedIn(card!) : zoneIn(card!, zone))
    // A zone found with no box: the editor is asked to show its lines, and the zone is looked at again until it has
    // one, or the wait is over and the jump says it could not show it
    let unboxedSince: number | undefined
    let retry: ReturnType<typeof setTimeout> | undefined
    function look() {
      if (done) return
      const found = target()
      if (found && !boxed(found)) {
        if (unboxedSince === undefined) {
          unboxedSince = Date.now()
          if (reveal!.lines)
            setFlash({ path: reveal!.path, ...reveal!.lines, nonce: reveal!.nonce })
        }
        if (Date.now() - unboxedSince > NO_BOX_MS) miss()
        else retry = setTimeout(look, 100)
        return
      }
      if (found) land(found)
      // Read after this render's state lands: the card opens and pins the lines in the same commit. Lines with no
      // zone are no miss: the file is shown, and the flash may land with a later layout
      else if (
        !byLines &&
        card!.dataset.ready === 'true' &&
        card!.dataset.revealNonce === String(reveal!.nonce)
      )
        miss()
    }
    card.addEventListener(FILE_READY_EVENT, look)
    for (const type of USER_INPUT) container?.addEventListener(type, userMoved, { passive: true })
    const safety = setTimeout(() => {
      if (done) return
      const found = target()
      if (found && boxed(found)) land(found)
      else miss()
    }, ZONE_SAFETY_MS)
    // The card may be laid out already, and then fires no event: look once this jump's open has rendered
    const first = setTimeout(look, 0)
    return () => {
      finish()
      clearTimeout(first)
      stopSettle()
      if (flashTimer) clearTimeout(flashTimer)
    }
    // Once per request: a new nonce is a new jump
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [nonce, loaded])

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
  const additions = ordered.reduce((sum, file) => sum + file.additions, 0)
  const deletions = ordered.reduce((sum, file) => sum + file.deletions, 0)
  const unavailable = [
    findings.isError && 'findings',
    hints.isError && 'hints',
    threads.isError && 'review threads',
  ].filter(Boolean)

  return (
    <DiffActionsContext.Provider value={actions}>
      <AnnotationActionsContext.Provider value={owners}>
        <div className="diff-workspace" ref={root} data-scroll-root>
          <div className="diff-toolbar">
            {toolbarStart}
            <AnnotationFilterControl page={annotations.page} filter={filter} onChange={setFilter} />
            <span className="diff-progress">
              {viewedCount} of {ordered.length} files viewed
            </span>
            <span
              className="diff-totals"
              aria-label={`${additions} additions, ${deletions} deletions`}
            >
              <span className="additions">+{additions}</span>{' '}
              <span className="deletions">−{deletions}</span>
            </span>
            <span className="diff-toolbar-spacer" />
            <div className="diff-mode" role="group" aria-label="Diff layout">
              <Button
                size="sm"
                variant="invisible"
                aria-pressed={mode === 'unified'}
                onClick={() => setMode('unified')}
              >
                Unified
              </Button>
              <Button
                size="sm"
                variant="invisible"
                aria-pressed={mode === 'split'}
                onClick={() => setMode('split')}
              >
                Split
              </Button>
            </div>
          </div>
          <AnnotationStatus page={annotations.page} failed={annotations.isError} />
          {unavailable.length > 0 && (
            <p className="diff-error" role="status">
              Could not load the {unavailable.join(' and ')}. Their zones show what the annotations
              carry, without their full text.
            </p>
          )}
          {setViewed.isError && (
            <p className="diff-error" role="status">
              Could not save the viewed state
            </p>
          )}
          {ordered.length === 0 && <p className="diff-note">No changed files</p>}
          <div className="diff-stack">
            {ordered.map((file) => (
              <FileDiffCard
                key={file.path}
                pr={pr}
                head={head}
                mergeBase={mergeBase}
                file={file}
                annotations={placed.get(file.path) ?? NO_ANNOTATIONS}
                findings={badges.get(file.path)?.find((b) => b.kind === 'finding')}
                mode={mode}
                focused={focusedPath === file.path}
                onFocus={setFocusedPath}
                onViewed={onViewed}
                openNonce={opened?.path === file.path ? opened.nonce : undefined}
                revealLines={opened?.path === file.path ? opened.lines : undefined}
              />
            ))}
          </div>
        </div>
      </AnnotationActionsContext.Provider>
    </DiffActionsContext.Provider>
  )
}
