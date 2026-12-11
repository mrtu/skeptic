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
import { buildTree, filesInTreeOrder } from '../model/tree'
import { findingSummaryByPath, targetsForPath, type ZoneTarget } from '../model/zones'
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
}

const NO_TARGETS: readonly ZoneTarget[] = []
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
}: DiffWorkspaceProps) {
  const files = usePrFiles(pr, head)
  const findings = usePrFindings(pr)
  const hints = usePrHints(pr, head)
  const threads = usePrThreads(pr, head)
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
    () => ({ selectedFindingKey, openFinding: onOpenFinding, flash, ...code }),
    [selectedFindingKey, onOpenFinding, flash, code],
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
  // A jump to a zone waits for the findings, hints and threads too: without them a file shows none of its zones
  const zonesKnown = !findings.isPending && !hints.isPending && !threads.isPending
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
      ...(reveal.zone && reveal.lines ? { lines: reveal.lines } : {}),
    })
    if (reveal.focus && card.dataset.binary !== 'true') setFocusedPath(reveal.path)
    card.scrollIntoView?.({ block: 'start' })
    if (!reveal.zone) {
      card.querySelector<HTMLElement>('.file-diff-header')?.focus({ preventScroll: true })
      return settleOn(root.current, card)
    }
    // To a zone: keep the card in view while it mounts, and look for the zone each time the card says it has laid
    // its zones out. Only a card laid out without the zone, or one stuck past the safety time, is a miss (FIX-31)
    const zone = reveal.zone
    let stopSettle = settleOn(root.current, card)
    let flashTimer: ReturnType<typeof setTimeout> | undefined
    let done = false
    const finish = () => {
      done = true
      card.removeEventListener(FILE_READY_EVENT, look)
      clearTimeout(safety)
    }
    const land = (found: HTMLElement) => {
      finish()
      stopSettle()
      found.scrollIntoView?.({ block: 'center' })
      // The files above may still grow: the zone is kept in view until they settle, as a file is
      stopSettle = settleOn(root.current, found, 'center')
      if (reveal.lines) {
        setFlash({ path: reveal.path, ...reveal.lines, nonce: reveal.nonce })
        flashTimer = setTimeout(() => setFlash(undefined), FLASH_MS)
      }
    }
    const miss = () => {
      finish()
      missed.current?.(reveal)
    }
    function look() {
      if (done) return
      const found = zoneIn(card!, zone)
      if (found) land(found)
      // Read after this render's state lands: the card opens and pins the lines in the same commit
      else if (
        card!.dataset.ready === 'true' &&
        card!.dataset.revealNonce === String(reveal!.nonce)
      )
        miss()
    }
    card.addEventListener(FILE_READY_EVENT, look)
    const safety = setTimeout(() => {
      if (done) return
      const found = zoneIn(card, zone)
      if (found) land(found)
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
      <div className="diff-workspace" ref={root} data-scroll-root>
        <div className="diff-toolbar">
          {toolbarStart}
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
        <div className="diff-stack">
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
              openNonce={opened?.path === file.path ? opened.nonce : undefined}
              revealLines={opened?.path === file.path ? opened.lines : undefined}
            />
          ))}
        </div>
      </div>
    </DiffActionsContext.Provider>
  )
}
