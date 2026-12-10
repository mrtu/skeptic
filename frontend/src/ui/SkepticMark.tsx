import { Icon } from './Icon'
import { Tooltip } from './Tooltip'

/**
 * The glyph's drawing, a 16 by 16 magnifier whose lens holds a raised-eyebrow arc and an eye (UX §1.5). The same
 * paths make `public/favicon.svg`. Strokes and fills are `currentColor`, so CSS gives the mark its colour.
 */
function Glyph({ size }: { size: number }) {
  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 16 16"
      fill="none"
      stroke="currentColor"
      strokeLinecap="round"
      aria-hidden="true"
      focusable="false"
    >
      <circle cx="6.75" cy="6.75" r="5" strokeWidth="1.5" />
      <path d="M10.4 10.4 14.5 14.5" strokeWidth="2" />
      <path d="M3.9 6.1C5.1 4.2 7.3 3.8 9.4 5" strokeWidth="1.25" />
      <circle cx="6.9" cy="7.9" r="1.1" fill="currentColor" stroke="none" />
    </svg>
  )
}

/** Who wrote an item, from its origin and whether the user edited it (UX §1.5). */
export type Authorship = 'agent' | 'human' | 'agent-edited'

/**
 * Finding origins (`FILE`, `SUBMISSION`, `HUMAN`) and draft origins (`AGENT`, `HUMAN`, `EDITED`). `FILE`,
 * `SUBMISSION` and `AGENT` are the agent.
 */
export type Origin = 'FILE' | 'SUBMISSION' | 'HUMAN' | 'AGENT' | 'EDITED'

/**
 * The rule of UX §1.5: the agent's item is the agent's until the user edits it, then it is "edited by you". Text the
 * user typed is never marked as the agent's.
 */
export function authorshipOf(origin: Origin, edited = false): Authorship {
  if (origin === 'HUMAN') return 'human'
  if (origin === 'EDITED' || edited) return 'agent-edited'
  return 'agent'
}

/** Where the agent's item came from, for the mark's tooltip. Every field is optional. */
export interface AgentDetail {
  job?: string
  model?: string
  /** A date or date-time, shown as given. */
  date?: string
}

const AGENT = 'Written by the agent'
const HUMAN = 'Written by you'
const EDITED = 'Written by the agent, edited by you'

function describe(base: string, detail?: AgentDetail): string {
  const parts = [detail?.job ? `job ${detail.job}` : undefined, detail?.model, detail?.date].filter(
    Boolean,
  )
  return parts.length > 0 ? `${base} (${parts.join(', ')})` : base
}

interface MarkProps {
  size?: number
  /**
   * Gives the mark a tooltip and makes it focusable so the tooltip is reachable by keyboard. Off in dense lists
   * whose row already says who wrote it; the accessible name stays either way.
   */
  tooltip?: boolean
  className?: string
}

function Mark({
  label,
  kind,
  tooltip,
  className,
  children,
}: {
  label: string
  kind: Authorship
  tooltip: boolean
  className?: string
  children: React.ReactNode
}) {
  const mark = (
    <span
      role="img"
      aria-label={label}
      className={['sk-mark', `sk-mark-${kind}`, className].filter(Boolean).join(' ')}
      tabIndex={tooltip ? 0 : undefined}
    >
      {children}
    </span>
  )
  return tooltip ? <Tooltip content={label}>{mark}</Tooltip> : mark
}

/** The Skeptic mark: on everything the agent wrote, in `--sk-done`. */
export function SkepticMark({
  size = 16,
  tooltip = true,
  className,
  detail,
}: MarkProps & { detail?: AgentDetail }) {
  return (
    <Mark label={describe(AGENT, detail)} kind="agent" tooltip={tooltip} className={className}>
      <Glyph size={size} />
    </Mark>
  )
}

/** The person icon: on what the user wrote. */
export function HumanMark({ size = 16, tooltip = true, className }: MarkProps) {
  return (
    <Mark label={HUMAN} kind="human" tooltip={tooltip} className={className}>
      <Icon name="person" size={size} />
    </Mark>
  )
}

/** The agent's mark with the edit mark: written by the agent, edited by the user. */
export function EditedMark({
  size = 16,
  tooltip = true,
  className,
  detail,
}: MarkProps & { detail?: AgentDetail }) {
  return (
    <Mark
      label={describe(EDITED, detail)}
      kind="agent-edited"
      tooltip={tooltip}
      className={className}
    >
      <Glyph size={size} />
      <Icon name="pencil" size={Math.round(size * 0.75)} className="sk-mark-edit" />
    </Mark>
  )
}

/** The right mark for an item's origin and edit state. */
export function OriginMark({
  origin,
  edited = false,
  detail,
  ...props
}: MarkProps & { origin: Origin; edited?: boolean; detail?: AgentDetail }) {
  switch (authorshipOf(origin, edited)) {
    case 'human':
      return <HumanMark {...props} />
    case 'agent-edited':
      return <EditedMark detail={detail} {...props} />
    case 'agent':
      return <SkepticMark detail={detail} {...props} />
  }
}
