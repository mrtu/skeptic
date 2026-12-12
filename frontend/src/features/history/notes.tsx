import { Icon, RelativeTime } from '../../ui'
import {
  kindSpec,
  kindWord,
  SourceMark,
  StateBadges,
  type Annotation,
  type AnnotationPage,
} from '../annotations'
import { shortSymbol } from '../code/symbols'
import { CodeRefLink, parseCodeRef } from '../refs'
import { revealInvisible } from '../review/markdown'
import type { ActivityItem } from './api'
import { JobLink } from './Event'

/**
 * Graph notes and stage notes on the time lines (REF-5, §3.2's Timeline column): rows by kind beside the findings'
 * events, each with who wrote it, when, what it says (untrusted text, as text) and a link to the method or call it is
 * on. They come from the annotation page, not the event log: a note has no events of its own.
 */
export const TIMELINE_KINDS: ReadonlySet<string> = new Set(['graph-note', 'stage-note'])

/** The page's notes for a time line, newest first. */
export function timelineNotes(page: AnnotationPage | undefined): Annotation[] {
  return (page?.items ?? [])
    .filter((a) => TIMELINE_KINDS.has(a.kind))
    .sort((a, b) => Date.parse(b.provenance.at) - Date.parse(a.provenance.at))
}

export type ActivityRow =
  { type: 'item'; item: ActivityItem; index: number } | { type: 'note'; note: Annotation }

/**
 * The activity's items and the notes in one time line, newest first. While older activity is still to load, notes
 * older than the oldest item shown wait for it, so a note never sits above activity that happened after it.
 */
export function mergeActivity(
  items: readonly ActivityItem[],
  notes: readonly Annotation[],
  complete: boolean,
): ActivityRow[] {
  const oldest = items.length > 0 ? Date.parse(items[items.length - 1]!.at) : Infinity
  const shown = notes.filter((n) => complete || Date.parse(n.provenance.at) >= oldest)
  const rows: ActivityRow[] = []
  let n = 0
  items.forEach((item, index) => {
    const at = Date.parse(item.at)
    while (n < shown.length && Date.parse(shown[n]!.provenance.at) > at) {
      rows.push({ type: 'note', note: shown[n++]! })
    }
    rows.push({ type: 'item', item, index })
  })
  while (n < shown.length) rows.push({ type: 'note', note: shown[n++]! })
  return rows
}

const overlaps = (a: { start: number; end: number }, b: { start: number; end: number }) =>
  a.start <= b.end && b.start <= a.end

/**
 * The notes a run left that bear on one finding, for its Timeline: by the same job, on a symbol its flow passes
 * through or a call between two of them, or on lines that meet its anchors.
 */
export function notesOfFinding(
  page: AnnotationPage | undefined,
  findingKey: string,
  jobs: ReadonlySet<string>,
): Annotation[] {
  if (!page) return []
  const own = page.items.filter((a) => a.owner.id === findingKey)
  const symbols = new Set<string>()
  const lines: { path: string; start: number; end: number }[] = []
  for (const a of own) {
    for (const t of a.targets) {
      const at = t.resolved.at ?? t.ref
      if (a.kind === 'flow-step' && at.symbol) symbols.add(at.symbol)
      if (a.kind === 'finding' && at.path && at.lines) lines.push({ path: at.path, ...at.lines })
    }
  }
  return timelineNotes(page).filter((note) => {
    if (!note.provenance.job || !jobs.has(note.provenance.job)) return false
    return note.targets.some((t) => {
      const at = t.resolved.at ?? t.ref
      const symbol = at.symbol ?? t.ref.symbol
      const callee = at.callee ?? t.ref.callee
      if (symbol && symbols.has(symbol) && (!callee || symbols.has(callee))) return true
      return (
        !!at.path && !!at.lines && lines.some((l) => l.path === at.path && overlaps(l, at.lines!))
      )
    })
  })
}

/** What a note is on, in words: "on ExperimentService.save" or "on the call save → require". */
function onWhat(note: Annotation): string | undefined {
  const t = note.targets[0]
  if (!t) return undefined
  const at = t.resolved.at ?? t.ref
  const symbol = at.symbol ?? t.ref.symbol
  const callee = at.callee ?? t.ref.callee
  if (symbol && callee) return `on the call ${shortSymbol(symbol)} → ${shortSymbol(callee)}`
  if (symbol) return `on ${shortSymbol(symbol)}`
  return undefined
}

/**
 * One note on a time line: when, who (the Skeptic mark for the agent's, the person for the user's), the kind in words
 * ("Graph note · Condition", "Stage note 2 · S1"), the note itself as text, and a link to where it is. A note written
 * before the last push says so, dimmed.
 */
export function NoteEvent({ note }: { note: Annotation }) {
  const spec = kindSpec(note.kind)
  const t = note.targets[0]
  const ref = t ? parseCodeRef((t.resolved.at ?? t.ref).text) : undefined
  const where = onWhat(note)
  const job = note.provenance.job
  return (
    <div
      className={`hist-event-body hist-annotation${note.provenance.outOfDate ? ' hist-annotation-dimmed' : ''}`}
    >
      <div className="hist-event-line">
        <span className="hist-time">
          <RelativeTime date={note.provenance.at} />
        </span>
        <span className="hist-actor">
          <SourceMark annotation={note} />
          {job && <JobLink job={job} />}
        </span>
        <span className="hist-op hist-annotation-kind" data-kind={note.kind}>
          <Icon name={spec.icon} size={12} className="hist-annotation-icon" />
          {kindWord(note, spec)}
        </span>
        {ref && (
          <CodeRefLink codeRef={ref} compact className="hist-annotation-ref" what={spec.label}>
            {where ? <code className="ref-link-label">{revealInvisible(where)}</code> : undefined}
          </CodeRefLink>
        )}
        {t && <StateBadges annotation={note} target={0} />}
      </div>
      <p className="hist-annotation-text">{revealInvisible(note.title)}</p>
    </div>
  )
}
