import {
  Badge,
  Button,
  HumanMark,
  Icon,
  OriginMark,
  RelativeTime,
  SEVERITY_TONES,
  SeverityBadge,
  SkepticMark,
  type IconName,
} from '../../ui'
import { shortSymbol } from '../code/symbols'
import { CodeRefLink, parseCodeRef } from '../refs'
import { revealInvisible, SafeMarkdown } from '../review/markdown'
import { useAnnotationActions } from './context'
import type {
  Annotation,
  Finding,
  Hint,
  KindSpec,
  MarkLook,
  PlacedAnnotation,
  ReviewThread,
  RowProps,
  TreeBadgeProps,
  ZoneProps,
} from './types'

// Every title, excerpt, author and name here is untrusted (DESIGN §11.4): a text node with its invisible characters
// shown as markers, or Markdown through SafeMarkdown for the kind's own full text. Nothing here sets HTML.

/** Untrusted text as shown: every invisible character (bidi controls, zero-width, tags) as a visible marker. */
export const shown = (text: string) => revealInvisible(text)

export const HINT_LABELS: Record<Hint['kind'], string> = {
  INTENT: 'Intent',
  RISK: 'Risk',
  QUESTION: 'Question',
  USE_CASE: 'Use case',
  TEST_GAP: 'Test gap',
}

export const STATUS_WORDS: Record<Finding['status'], string> = {
  DRAFT: 'draft',
  OPEN: 'open',
  FIXED: 'fixed',
  NOT_RELEVANT: 'not relevant',
  VOIDED: 'voided',
  REGRESSED: 'regressed',
}

/** An annotation's state as its kind says it: a finding's in the finding words, any other as sent. */
function statusWord(annotation: Annotation): string {
  const state = annotation.status.state
  if (annotation.kind === 'finding' && state in STATUS_WORDS)
    return STATUS_WORDS[state as Finding['status']]
  return shown(state)
}

const NOTE_WORDS: Record<string, string> = {
  CONDITION: 'Condition',
  GUARD: 'Guard',
  EFFECT: 'Effect',
  NOTE: 'Note',
}

const OUT_OF_DATE: Record<string, string> = {
  HEAD_CHANGED: 'written at',
  OVERLAY_CHANGED: 'overlay changed',
}

/** The kind's word for an annotation, with what its data adds: "Hint · Risk", "Graph note · Guard". */
export function kindWord(annotation: Annotation, spec: KindSpec): string {
  const data = annotation.data
  switch (data.kind) {
    case 'hint':
      return `${spec.label} · ${HINT_LABELS[data.hint] ?? shown(data.hint)}`
    case 'graph-note':
      return `${spec.label} · ${NOTE_WORDS[data.note] ?? shown(data.note)}`
    case 'signal':
      return `${spec.label} · ${shown(data.signal)}`
    case 'flow-step':
      return `${spec.label} ${data.step}`
    case 'stage-note':
      return `${spec.label} ${data.order} · ${shown(data.story)}`
    case 'overlay-flag':
      return `${spec.label} · ${shown(data.flag)}`
    case 'overlay-note':
      return `${spec.label} · ${shown(data.note)}`
    default:
      return spec.label
  }
}

/** The target's ref as the locator reads it, or undefined when its text is not one. */
function refOf(annotation: Annotation, target: number) {
  const t = annotation.targets[target]
  return t ? parseCodeRef(t.ref.text) : undefined
}

const STATE_WORDS: Record<string, { word: string; tone: 'attention' | 'danger' | 'neutral' }> = {
  MOVED: { word: 'moved', tone: 'attention' },
  CODE_CHANGED: { word: 'code changed', tone: 'attention' },
  LOST: { word: 'lost', tone: 'danger' },
  UNRESOLVED: { word: 'not found', tone: 'neutral' },
}

/**
 * How the target was carried to the head (Q3) and whether the annotation may no longer hold: "moved" (with where from
 * in the tooltip), "code changed", "lost", and "written at a1b2c3d" for one made before the last push.
 */
export function StateBadges({ annotation, target }: { annotation: Annotation; target: number }) {
  const t = annotation.targets[target]
  const state = t ? STATE_WORDS[t.resolved.state] : undefined
  const out = annotation.provenance.outOfDate
  return (
    <>
      {t?.role === 'RELATED' && <Badge className="diff-zone-tag">related</Badge>}
      {state && (
        <Badge
          tone={state.tone}
          className="diff-zone-tag ann-state"
          tooltip={shown(t?.resolved.reason ?? state.word)}
        >
          {state.word}
        </Badge>
      )}
      {out && (
        <Badge
          className="diff-zone-tag ann-out-of-date"
          tooltip="It may no longer hold at this head: shown as it was, never regenerated unasked"
        >
          {OUT_OF_DATE[out] ?? 'out of date'}
          {out === 'HEAD_CHANGED' ? ` ${annotation.provenance.commit.slice(0, 7)}` : ''}
        </Badge>
      )}
    </>
  )
}

function zoneClasses(entry: PlacedAnnotation, extra: string): string {
  const t = entry.annotation.targets[entry.target]
  return [
    'diff-zone',
    `diff-zone-${entry.annotation.kind.replace(/[^a-z-]/g, '')}`,
    extra,
    t?.resolved.state === 'LOST' ? 'ann-lost' : undefined,
    entry.annotation.provenance.outOfDate ? 'ann-dimmed' : undefined,
  ]
    .filter(Boolean)
    .join(' ')
}

/** The excerpt, plain text: never the full body, which stays with the kind (§3.1). */
function Excerpt({ text }: { text: string | undefined }) {
  if (!text) return null
  return <p className="ann-excerpt">{shown(text)}</p>
}

/**
 * A symbol or call the annotation is about: a link to its declaration or call site, named by the symbol. Lines need
 * none in their own zone.
 */
function SymbolLink({ annotation, target }: { annotation: Annotation; target: number }) {
  const t = annotation.targets[target]
  const ref = t ? parseCodeRef((t.resolved.at ?? t.ref).text) : undefined
  if (!ref?.symbol) return null
  const name =
    ref.callee !== undefined
      ? `${shortSymbol(ref.symbol)} → ${shortSymbol(ref.callee)}`
      : shortSymbol(ref.symbol)
  return (
    <CodeRefLink codeRef={ref} compact what={shown(name)} className="ann-symbol">
      <code className="ref-link-label">{shown(name)}</code>
    </CodeRefLink>
  )
}

// ---------------------------------------------------------------- findings

function FindingZone({ entry }: ZoneProps) {
  const { openFinding, selectedFindingKey, findings } = useAnnotationActions()
  const { annotation } = entry
  const key = annotation.owner.id
  const finding = findings.get(key)
  const data = annotation.data.kind === 'finding' ? annotation.data : undefined
  const severity = finding?.severity ?? data?.severity ?? 'NIT'
  const fileId = finding?.fileId ?? data?.fileId
  const selected = selectedFindingKey === key
  const body = finding?.body
  return (
    <div
      className={zoneClasses(
        entry,
        `diff-zone-${severity.toLowerCase()}${selected ? ' selected' : ''}`,
      )}
      data-finding-key={key}
      data-zone={entry.id}
      data-annotation={annotation.id}
      // Focus in the zone selects the finding in the right pane, without moving the diff (P9)
      onFocus={() => {
        if (!selected) openFinding(key, 'diff')
      }}
    >
      <div className="diff-zone-head">
        {finding ? (
          <OriginMark
            origin={finding.origin}
            edited={finding.pendingEdits.length > 0}
            size={14}
            tooltip={false}
          />
        ) : (
          annotation.source === 'AGENT' && <SkepticMark size={14} tooltip={false} />
        )}
        <SeverityBadge severity={severity} />
        {fileId && <span className="diff-zone-id">{shown(fileId)}</span>}
        <button
          type="button"
          className="diff-zone-title"
          onClick={() => openFinding(key, 'diff')}
          aria-pressed={selected}
        >
          {shown(finding?.title ?? annotation.title)}
        </button>
        <span className="diff-zone-status">
          {finding ? STATUS_WORDS[finding.status] : statusWord(annotation)}
        </span>
        <StateBadges annotation={annotation} target={entry.target} />
        {finding?.anchors[entry.target]?.drifted && (
          <Badge
            tone="severe"
            className="diff-zone-tag drifted"
            tooltip="The anchored lines changed since the review: this may no longer be the right place"
          >
            drifted
          </Badge>
        )}
      </div>
      {body ? (
        <details className="diff-zone-body" open={selected || undefined}>
          <summary>Details</summary>
          <SafeMarkdown>{body}</SafeMarkdown>
        </details>
      ) : (
        annotation.excerpt && (
          <details className="diff-zone-body" open={selected || undefined}>
            <summary>Details</summary>
            <Excerpt text={annotation.excerpt} />
          </details>
        )
      )}
    </div>
  )
}

// ---------------------------------------------------------------- hints

function HintZone({ entry, spec }: ZoneProps) {
  const { hints } = useAnnotationActions()
  const { annotation } = entry
  const hint = hints.get(annotation.owner.id)
  const state = hint?.state ?? annotation.status.state
  return (
    <div
      className={zoneClasses(entry, `diff-zone-hint-${state.replace(/[^A-Za-z_-]/g, '')}`)}
      data-zone={entry.id}
      data-annotation={annotation.id}
    >
      <div className="diff-zone-head">
        <SkepticMark size={14} tooltip={false} />
        <span className="diff-zone-kind">{kindWord(annotation, spec)}</span>
        <StateBadges annotation={annotation} target={entry.target} />
      </div>
      {hint ? <SafeMarkdown>{hint.text}</SafeMarkdown> : <Excerpt text={annotation.title} />}
    </div>
  )
}

// ---------------------------------------------------------------- GitHub threads

function Comments({ thread }: { thread: ReviewThread }) {
  return (
    <ol className="diff-zone-comments">
      {thread.comments.map((comment, index) => (
        <li key={index}>
          <div className="diff-zone-author">
            <Icon name="person" size={12} />
            <span className="diff-zone-author-name">{shown(comment.author)}</span>
            {comment.createdAt && (
              <>
                {' · '}
                <RelativeTime date={comment.createdAt} />
              </>
            )}
          </div>
          {/* GitHub's own Markdown: its raw HTML (a bot's comment and picture) is dropped, never shown as markup */}
          <SafeMarkdown html="drop">{comment.body}</SafeMarkdown>
        </li>
      ))}
    </ol>
  )
}

function ThreadZone({ entry, spec }: ZoneProps) {
  const { threads } = useAnnotationActions()
  const { annotation } = entry
  const thread = threads.get(annotation.owner.id)
  const data = annotation.data.kind === 'github-thread' ? annotation.data : undefined
  const resolved = thread?.resolved ?? data?.resolved ?? false
  const count = thread?.comments.length ?? data?.comments ?? 1
  const words = `${count} ${count === 1 ? 'comment' : 'comments'}`
  const content = thread ? (
    <Comments thread={thread} />
  ) : (
    <div className="ann-thread-summary">
      {annotation.provenance.by && (
        <div className="diff-zone-author">
          <Icon name="person" size={12} />
          <span className="diff-zone-author-name">{shown(annotation.provenance.by)}</span>
        </div>
      )}
      <Excerpt text={annotation.title} />
      <Excerpt text={annotation.excerpt} />
    </div>
  )
  return (
    <div
      className={zoneClasses(entry, `diff-zone-thread${resolved ? ' resolved' : ''}`)}
      data-zone={entry.id}
      data-annotation={annotation.id}
    >
      {resolved ? (
        <details>
          <summary>
            Resolved thread · {words} <StateBadges annotation={annotation} target={entry.target} />
          </summary>
          {content}
        </details>
      ) : (
        <>
          <div className="diff-zone-head">
            <Icon name="comment-discussion" size={14} />
            <span className="diff-zone-kind">{spec.label}</span>
            {!thread && <span className="diff-zone-status">{words}</span>}
            {data?.outdated && <Badge className="diff-zone-tag">outdated</Badge>}
            <StateBadges annotation={annotation} target={entry.target} />
          </div>
          {content}
        </>
      )}
    </div>
  )
}

// ---------------------------------------------------------------- every other kind, and unknown ones

/** Opens the native object the annotation stands for, where its actions are (§3.3). Only findings have a panel here. */
function OwnerAction({ annotation }: { annotation: Annotation }) {
  const { openFinding } = useAnnotationActions()
  if (annotation.owner.kind !== 'finding' || annotation.kind === 'finding') return null
  return (
    <Button
      size="sm"
      variant="invisible"
      className="ann-owner"
      onClick={() => openFinding(annotation.owner.id, 'diff')}
    >
      Open finding
    </Button>
  )
}

/**
 * Who wrote an annotation (UX §1.5): the Skeptic mark on the agent's (a graph note, a stage note), the person on the
 * user's, nothing on what an analysis, the index, GitHub or the overlay produced (their kind says it).
 */
export function SourceMark({ annotation, size = 14 }: { annotation: Annotation; size?: number }) {
  const { job, at } = annotation.provenance
  if (annotation.source === 'AGENT')
    return (
      <SkepticMark
        size={size}
        tooltip={false}
        className="ann-source"
        detail={{ ...(job ? { job } : {}), date: at }}
      />
    )
  if (annotation.source === 'USER')
    return <HumanMark size={size} tooltip={false} className="ann-source" />
  return null
}

/** The generic zone (§3.2): the kind's icon and word, the title, the status, the symbol it is about, the excerpt. */
export function GenericZone({ entry, spec }: ZoneProps) {
  const { annotation } = entry
  return (
    <div
      className={zoneClasses(entry, `ann-zone sk-tone-${annotation.status.tone}`)}
      data-zone={entry.id}
      data-annotation={annotation.id}
    >
      <div className="diff-zone-head">
        <Icon name={spec.icon} size={14} className="ann-icon" />
        <SourceMark annotation={annotation} />
        <span className="diff-zone-kind">{kindWord(annotation, spec)}</span>
        <span className="ann-title">{shown(annotation.title)}</span>
        <span className="diff-zone-status">{shown(annotation.status.state)}</span>
        <SymbolLink annotation={annotation} target={entry.target} />
        <StateBadges annotation={annotation} target={entry.target} />
        <OwnerAction annotation={annotation} />
      </div>
      <Excerpt text={annotation.excerpt} />
    </div>
  )
}

/** A list row (§3.2): what a gutter mark opens, and any list of annotations. */
export function GenericRow({ annotation, spec, target = 0 }: RowProps) {
  const { openFinding, selectedFindingKey } = useAnnotationActions()
  const ref = refOf(annotation, target)
  const finding = annotation.kind === 'finding'
  const title = shown(annotation.title)
  return (
    <li
      className={`ann-row sk-tone-${annotation.status.tone}${annotation.provenance.outOfDate ? ' ann-dimmed' : ''}`}
      data-annotation={annotation.id}
    >
      <Icon name={spec.icon} size={12} className="ann-icon" />
      {!finding && <SourceMark annotation={annotation} size={12} />}
      <span className="ann-row-kind">{kindWord(annotation, spec)}</span>
      {finding ? (
        <button
          type="button"
          className="ann-row-title diff-zone-title"
          aria-pressed={selectedFindingKey === annotation.owner.id}
          onClick={() => openFinding(annotation.owner.id, 'diff')}
        >
          {title}
        </button>
      ) : (
        <span className="ann-row-title">{title}</span>
      )}
      <span className="diff-zone-status">{statusWord(annotation)}</span>
      {ref && <CodeRefLink codeRef={ref} compact className="ann-row-ref" />}
      <StateBadges annotation={annotation} target={target} />
      <OwnerAction annotation={annotation} />
    </li>
  )
}

// ---------------------------------------------------------------- tree badges

const plural = (n: number, spec: KindSpec) =>
  `${n} ${n === 1 ? spec.label : spec.plural}`.toLowerCase()

/** A count with the worst severity's colour: the finding badge the tree has always had. */
export function FindingBadge({ count, spec }: TreeBadgeProps) {
  return (
    <span
      className={`tree-findings sk-tone-${SEVERITY_TONES[count.worst ?? 'NIT']}`}
      aria-label={plural(count.count, spec)}
    >
      {count.count}
    </span>
  )
}

export function CountBadge({ count, spec }: TreeBadgeProps) {
  return (
    <span
      className={`tree-ann tree-ann-count sk-tone-${count.tone}`}
      role="img"
      aria-label={plural(count.count, spec)}
      data-kind={count.kind}
    >
      <Icon name={spec.icon} size={12} />
      {count.count}
    </span>
  )
}

export function DotBadge({ count, spec }: TreeBadgeProps) {
  return (
    <span
      className={`tree-ann tree-ann-dot sk-tone-${count.tone}`}
      role="img"
      aria-label={plural(count.count, spec)}
      data-kind={count.kind}
    />
  )
}

// ---------------------------------------------------------------- the specs

const toneMark =
  (icon: IconName) =>
  (annotation: Annotation): MarkLook => ({ icon, tone: annotation.status.tone })

interface Options {
  kind: string
  label: string
  plural: string
  icon: IconName
  surfaces: KindSpec['surfaces']
  defaultSurface: KindSpec['defaultSurface']
  inDiff?: boolean
  /** The Flow view's drawing: a chip unless said. */
  flow?: KindSpec['flow']
  order: number
  Zone?: KindSpec['renderers']['Zone']
  TreeBadge?: KindSpec['renderers']['TreeBadge']
  Row?: KindSpec['renderers']['Row']
}

export function spec(o: Options): KindSpec {
  return {
    kind: o.kind,
    label: o.label,
    plural: o.plural,
    icon: o.icon,
    surfaces: o.surfaces,
    defaultSurface: o.defaultSurface,
    inDiff: o.inDiff ?? true,
    flow: o.flow ?? 'chip',
    order: o.order,
    known: true,
    renderers: {
      Zone: o.Zone ?? GenericZone,
      mark: toneMark(o.icon),
      ...(o.TreeBadge ? { TreeBadge: o.TreeBadge } : {}),
      Row: o.Row ?? GenericRow,
    },
  }
}

const ZONE = ['off', 'gutter', 'zone'] as const
const GUTTER = ['off', 'gutter'] as const

/**
 * The kinds of §3.2, with Q7's defaults: signals and overlay notes are gutter marks, and zones through the filter.
 * Story nodes are drawn by the Flow view only. Draft comments are no annotation: they stay on the Review tab.
 */
export const KINDS: readonly KindSpec[] = [
  spec({
    kind: 'finding',
    flow: 'off',
    label: 'Finding',
    plural: 'Findings',
    icon: 'alert',
    surfaces: ZONE,
    defaultSurface: 'zone',
    order: 0,
    Zone: FindingZone,
    TreeBadge: FindingBadge,
  }),
  spec({
    kind: 'hint',
    label: 'Hint',
    plural: 'Hints',
    icon: 'light-bulb',
    surfaces: ZONE,
    defaultSurface: 'zone',
    order: 1,
    Zone: HintZone,
    TreeBadge: DotBadge,
  }),
  spec({
    kind: 'github-thread',
    flow: 'off',
    label: 'GitHub thread',
    plural: 'GitHub threads',
    icon: 'comment-discussion',
    surfaces: ZONE,
    defaultSurface: 'zone',
    order: 2,
    Zone: ThreadZone,
    TreeBadge: CountBadge,
  }),
  spec({
    kind: 'graph-note',
    flow: 'label',
    label: 'Graph note',
    plural: 'Graph notes',
    icon: 'workflow',
    surfaces: ZONE,
    defaultSurface: 'zone',
    order: 3,
    TreeBadge: DotBadge,
  }),
  spec({
    kind: 'overlay-flag',
    label: 'Overlay flag',
    plural: 'Overlay flags',
    icon: 'shield',
    surfaces: ZONE,
    defaultSurface: 'zone',
    order: 4,
    TreeBadge: DotBadge,
  }),
  spec({
    kind: 'stage-note',
    flow: 'label',
    label: 'Stage note',
    plural: 'Stage notes',
    icon: 'list',
    surfaces: ZONE,
    defaultSurface: 'gutter',
    order: 5,
  }),
  spec({
    kind: 'signal',
    flow: 'off',
    label: 'Signal',
    plural: 'Signals',
    icon: 'info',
    surfaces: ZONE,
    defaultSurface: 'gutter',
    order: 6,
  }),
  spec({
    kind: 'overlay-note',
    flow: 'off',
    label: 'Overlay note',
    plural: 'Overlay notes',
    icon: 'pencil',
    surfaces: ZONE,
    defaultSurface: 'gutter',
    order: 7,
  }),
  spec({
    kind: 'flow-step',
    label: 'Flow step',
    plural: 'Flow steps',
    icon: 'iterations',
    surfaces: GUTTER,
    defaultSurface: 'gutter',
    order: 8,
  }),
  spec({
    kind: 'impacted-point',
    label: 'Impacted point',
    plural: 'Impacted points',
    icon: 'sync',
    surfaces: GUTTER,
    defaultSurface: 'gutter',
    order: 9,
    TreeBadge: DotBadge,
  }),
  spec({
    kind: 'proposal-evidence',
    flow: 'off',
    label: 'Proposal evidence',
    plural: 'Proposal evidence',
    icon: 'search',
    surfaces: GUTTER,
    defaultSurface: 'off',
    order: 10,
  }),
  spec({
    kind: 'story-node',
    flow: 'off',
    label: 'Story node',
    plural: 'Story nodes',
    icon: 'workflow',
    surfaces: ['off'],
    defaultSurface: 'off',
    inDiff: false,
    order: 11,
  }),
]

/** An unknown kind (§3.2): a new backend kind never breaks the UI. Its name shows as text, its marks in the gutter. */
export function genericSpec(kind: string): KindSpec {
  const name = shown(kind.slice(0, 40))
  return {
    kind,
    label: name,
    plural: name,
    icon: 'dot',
    surfaces: ZONE,
    defaultSurface: 'gutter',
    inDiff: true,
    flow: 'chip',
    order: 100,
    known: false,
    renderers: { Zone: GenericZone, mark: toneMark('dot'), Row: GenericRow },
  }
}
