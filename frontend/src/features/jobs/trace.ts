import type { JobEvent, TraceStep } from './api'

/**
 * The live agent view's model (UX §4), built from a job's events alone: `recentEvents` plus whatever the stream
 * added, in any order and with repeats. Every string in it is untrusted and is only ever rendered as text.
 */

export type StepKind = TraceStep['kind'] | 'EVENT'
export type Outcome = NonNullable<TraceStep['outcome']>

export interface TraceRow {
  /** Stable across updates: the tool use id, else the event's sequence. */
  id: string
  sequence: number
  at: string
  kind: StepKind
  turn?: number
  tool?: string
  target?: string
  findingId?: string
  outcome?: Outcome
  /** The trace line of the step (its tool use or its text), for its full input. */
  traceOffset?: number
  /** The trace line of its outcome, for its result. */
  resultOffset?: number
  toolUseId?: string
  /** An event with no step (`stage-started`, `review-outcome`...): its type and summary. */
  eventType?: string
}

export interface Submissions {
  findings: number
  hints: number
  dispositions: number
}

export interface TraceCounters {
  turns: number
  toolCalls: number
  /** Distinct paths the agent read. */
  filesRead: number
  submissions: Submissions
  tokensIn?: number
  tokensOut?: number
  costUsd?: number
  /** True while the cost is the estimate from the usage, false once the result's real cost is in. */
  estimated: boolean
  /** The result event arrived: the run is over. */
  finished: boolean
}

export interface TraceModel {
  rows: TraceRow[]
  counters: TraceCounters
}

/** Events in sequence order, one per sequence number: refetched recent events and streamed ones overlap. */
export function mergeEvents(...lists: readonly (readonly JobEvent[] | undefined)[]): JobEvent[] {
  const bySequence = new Map<number, JobEvent>()
  for (const list of lists) for (const event of list ?? []) bySequence.set(event.sequence, event)
  return [...bySequence.values()].sort((a, b) => a.sequence - b.sequence)
}

const SKEPTIC_TOOL = 'mcp__skeptic__'

/** `mcp__skeptic__submit_finding` reads `submit_finding`. Other names as sent. */
export function toolName(tool: string | undefined): string {
  if (!tool) return 'tool'
  return tool.startsWith(SKEPTIC_TOOL) ? tool.slice(SKEPTIC_TOOL.length) : tool
}

function submissionKind(tool: string | undefined): keyof Submissions | undefined {
  switch (toolName(tool)) {
    case 'submit_finding':
      return 'findings'
    case 'submit_hint':
      return 'hints'
    case 'submit_disposition':
      return 'dispositions'
    default:
      return undefined
  }
}

/** Events that only repeat what a step row already shows, or that the header counts. */
const QUIET_EVENTS = new Set(['usage', 'tool-result'])

/** Builds the rows and the header counters from events in sequence order (see {@link mergeEvents}). */
export function buildTrace(events: readonly JobEvent[]): TraceModel {
  const rows: TraceRow[] = []
  const byToolUse = new Map<string, TraceRow>()
  const read = new Set<string>()
  const submissions: Submissions = { findings: 0, hints: 0, dispositions: 0 }
  const counters: TraceCounters = {
    turns: 0,
    toolCalls: 0,
    filesRead: 0,
    submissions,
    estimated: true,
    finished: false,
  }

  for (const event of events) {
    const step = event.detail
    if (!step) {
      if (!QUIET_EVENTS.has(event.type)) {
        rows.push({
          id: `e${event.sequence}`,
          sequence: event.sequence,
          at: event.at,
          kind: 'EVENT',
          eventType: event.type,
          target: event.summary,
          traceOffset: event.traceOffset,
        })
      }
      continue
    }
    if (step.turn !== undefined && step.kind !== 'RESULT') {
      counters.turns = Math.max(counters.turns, step.turn)
    }
    // A step after a result is a new call, a repair or a resume: the run is not finished until its own result
    if (step.kind !== 'RESULT') counters.finished = false
    if (step.tokensIn !== undefined) counters.tokensIn = step.tokensIn
    if (step.tokensOut !== undefined) counters.tokensOut = step.tokensOut
    if (step.costUsd !== undefined && !counters.finished) {
      counters.costUsd = step.costUsd
      counters.estimated = step.estimated !== false
    }

    switch (step.kind) {
      case 'USAGE':
        break
      case 'RESULT':
        counters.finished = true
        if (step.turn !== undefined) counters.turns = Math.max(counters.turns, step.turn)
        if (step.costUsd !== undefined) {
          counters.costUsd = step.costUsd
          counters.estimated = false
        }
        rows.push({
          id: `e${event.sequence}`,
          sequence: event.sequence,
          at: event.at,
          kind: 'RESULT',
          turn: step.turn,
          target: step.target,
          traceOffset: event.traceOffset,
        })
        break
      case 'TEXT':
        rows.push({
          id: `e${event.sequence}`,
          sequence: event.sequence,
          at: event.at,
          kind: 'TEXT',
          turn: step.turn,
          target: step.target,
          traceOffset: event.traceOffset,
        })
        break
      case 'TOOL':
      case 'SUBMISSION': {
        const known = step.toolUseId ? byToolUse.get(step.toolUseId) : undefined
        if (known) {
          // The outcome of a step already shown (`tool-result`): update it in place
          if (step.outcome) {
            known.outcome = step.outcome
            known.resultOffset = event.traceOffset
          }
          if (step.target && !known.target) known.target = step.target
          if (step.findingId && !known.findingId) known.findingId = step.findingId
          break
        }
        const row: TraceRow = {
          id: step.toolUseId ? `t${step.toolUseId}` : `e${event.sequence}`,
          sequence: event.sequence,
          at: event.at,
          kind: step.kind,
          turn: step.turn,
          tool: step.tool,
          target: step.target,
          findingId: step.findingId,
          outcome: step.outcome,
          toolUseId: step.toolUseId,
        }
        if (step.outcome && event.type === 'tool-result') row.resultOffset = event.traceOffset
        else row.traceOffset = event.traceOffset
        rows.push(row)
        if (step.toolUseId) byToolUse.set(step.toolUseId, row)
        counters.toolCalls++
        if (step.kind === 'SUBMISSION') {
          const kind = submissionKind(step.tool)
          if (kind) submissions[kind]++
        } else if (step.tool === 'Read' && step.target) {
          read.add(step.target)
        }
        break
      }
    }
  }
  counters.filesRead = read.size
  return { rows, counters }
}
