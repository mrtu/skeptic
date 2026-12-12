import { Link } from '@tanstack/react-router'
import { useState } from 'react'
import {
  Badge,
  Button,
  Dialog,
  formatCost,
  JobStatusBadge,
  RelativeTime,
  SkepticMark,
  useMeta,
} from '../../ui'
import { revealInvisible } from '../review/markdown/text'
import { ExplainError, useRequestExplanation, type ExplanationAnswer } from './api'
import { AgentText } from './AgentText'
import { isRunning, outOfDateReasons, type Explanation, type OutOfDate } from './model'

/** The cap one explanation may spend when the app does not say (explain-mode §7.1: $5 by default). */
export const DEFAULT_EXPLAIN_BUDGET_USD = 5

/** Why an explanation is out of date, in words (§7.1: the page says which of the two it was). */
export const OUT_OF_DATE_WORDS: Record<OutOfDate, string> = {
  HEAD_CHANGED: 'The PR has new commits since it was written (HEAD_CHANGED)',
  OVERLAY_CHANGED:
    'The overlay of a module its stories touch has a new commit since it was written (OVERLAY_CHANGED)',
}

const ENDED_WORDS: Partial<Record<Explanation['status'], string>> = {
  FAILED: 'The explanation failed',
  NEEDS_ATTENTION: 'The explanation ended with something to look at',
  ABORTED: 'The explanation was stopped by the app',
  CANCELLED: 'The explanation was cancelled',
  INTERRUPTED: 'The explanation stopped when the app shut down',
  BUDGET_EXCEEDED: 'The explanation stopped at its cost cap',
}

export interface ExplanationPanelProps {
  pr: number
  /** The PR's latest head, to tell a new push. */
  head: string | undefined
  answer: ExplanationAnswer | undefined
  loading: boolean
  failed: boolean
  /** The story shown: its summary is shown here. */
  story: string | undefined
  /** Stage notes of this story on no node of its tree. */
  unplaced: number
}

/** The cap and what it runs on, from `/api/meta`: the lesser of this and what the head's cap leaves is spent. */
function useBudget() {
  const meta = useMeta()
  return {
    budget: meta?.explainBudgetUsd ?? DEFAULT_EXPLAIN_BUDGET_USD,
    model: meta?.explainModel,
    effort: meta?.explainEffort ?? 'medium',
  }
}

/**
 * The agent's explanation of the PR (explain-mode §7, §7.1): never started by itself. "Explain this PR" asks first,
 * naming what it may spend, then `POST /api/prs/{n}/explain` queues it and the panel says how it runs. Once written,
 * the story's flow summary is here and its stage notes are on the tree. Out of date after a push or an overlay
 * change, it says which, keeps the old text dimmed, and offers Regenerate, which asks again. All its text is the
 * agent's, marked and shown as text.
 */
export function ExplanationPanel({
  pr,
  head,
  answer,
  loading,
  failed,
  story,
  unplaced,
}: ExplanationPanelProps) {
  const [confirming, setConfirming] = useState(false)
  const request = useRequestExplanation(pr)
  const { budget, model, effort } = useBudget()
  const explanation = answer?.kind === 'found' ? answer.explanation : undefined
  const running = isRunning(explanation)
  const reasons = explanation ? outOfDateReasons(explanation, head) : []
  const confirm = () => {
    setConfirming(false)
    request.mutate()
  }
  const ask = (label: string) => (
    <Button
      size="sm"
      variant={explanation ? 'default' : 'primary'}
      icon="sync"
      disabled={running || request.isPending}
      onClick={() => setConfirming(true)}
    >
      {label}
    </Button>
  )
  const refused =
    request.error instanceof ExplainError && request.error.code !== 'EXPLAIN_RUNNING'
      ? request.error.message
      : request.isError && !(request.error instanceof ExplainError)
        ? 'Could not ask for an explanation. Try again.'
        : undefined
  const summary = explanation?.stories.find((s) => s.story === story)
  const detail = explanation
    ? {
        ...(explanation.job ? { job: explanation.job.id } : {}),
        model: explanation.model,
        ...(explanation.finishedAt ? { date: explanation.finishedAt } : {}),
      }
    : undefined

  return (
    <section className="explain-panel" aria-label="Explanation" data-state={stateOf(explanation)}>
      <div className="explain-panel-head">
        <SkepticMark size={14} />
        <h3 className="explain-panel-title">Explanation</h3>
        {explanation && !running && (
          <span className="explain-meta">
            {explanation.model} · {explanation.effort} · {formatCost(explanation.costUsd)}
            {explanation.finishedAt && (
              <>
                {' · '}
                <RelativeTime date={explanation.finishedAt} />
              </>
            )}
          </span>
        )}
        <span className="explain-spacer" />
        {!loading && !failed && !running && ask(explanation ? 'Regenerate' : 'Explain this PR')}
      </div>

      {loading && <p className="explain-meta">Loading the explanation...</p>}
      {failed && <p className="explain-error">Could not load the explanation.</p>}
      {!loading && !failed && !explanation && (
        <p className="explain-meta">
          Not explained yet. The agent can write a paragraph for each story and a note for each
          stage, read in place on the tree. It runs only when you ask, for at most{' '}
          {formatCost(budget)}.
        </p>
      )}
      {refused && (
        <p className="explain-error" role="alert">
          {refused}
        </p>
      )}

      {explanation && running && (
        <div className="explain-running" role="status">
          <JobStatusBadge status={explanation.status === 'REQUESTED' ? 'QUEUED' : 'RUNNING'} />
          <span>
            {explanation.status === 'REQUESTED'
              ? 'Waiting for its turn in the queue.'
              : 'The agent is reading the flows and writing the explanation.'}
            {explanation.costUsd > 0 && ` ${formatCost(explanation.costUsd)} so far.`}
          </span>
          {explanation.job && (
            <Link to="/jobs/$id" params={{ id: explanation.job.id }} className="explain-job">
              Job
            </Link>
          )}
        </div>
      )}

      {explanation && !running && reasons.length > 0 && (
        <div className="explain-stale" role="note" aria-label="Out of date">
          <Badge tone="attention" glyph="history">
            Out of date
          </Badge>
          <ul className="explain-stale-reasons">
            {reasons.map((r) => (
              <li key={r} data-reason={r}>
                {OUT_OF_DATE_WORDS[r]}
              </li>
            ))}
          </ul>
          <span className="explain-meta">
            Written at <code>{explanation.head.slice(0, 7)}</code>. Shown as it was, never redone
            unasked.
          </span>
        </div>
      )}

      {explanation && !running && ENDED_WORDS[explanation.status] && (
        <p className="explain-error">
          {ENDED_WORDS[explanation.status]}
          {explanation.reason ? `: ${explanation.reason}` : '.'}
          {explanation.stories.length > 0 && ' What it wrote before it stopped is kept.'}
        </p>
      )}

      {explanation && !running && (
        <div className="explain-summary" data-stale={reasons.length > 0 || undefined}>
          {summary ? (
            <p className="explain-flow">
              <AgentText text={summary.flowSummary} refs={explanation.refs} detail={detail} />
            </p>
          ) : (
            <p className="explain-meta">The explanation has nothing on this story.</p>
          )}
          <Dropped explanation={explanation} unplaced={unplaced} />
        </div>
      )}

      <Dialog
        open={confirming}
        onClose={() => setConfirming(false)}
        title={explanation ? 'Regenerate the explanation?' : 'Explain this PR?'}
        width="sm"
        footer={
          <>
            <Button size="sm" onClick={() => setConfirming(false)}>
              Cancel
            </Button>
            <Button size="sm" variant="primary" onClick={confirm}>
              Explain, up to {formatCost(budget)}
            </Button>
          </>
        }
      >
        <p className="explain-confirm">
          The agent reads this PR&apos;s stories, code and review, and writes a paragraph for each
          flow and a note for each stage. It may spend up to <strong>{formatCost(budget)}</strong>
          {model ? ` on ${model}` : ''} at {effort} effort, charged to this head&apos;s cost cap. It
          only reads: it cannot change findings or the overlay.
        </p>
      </Dialog>
    </section>
  )
}

function stateOf(explanation: Explanation | undefined): string {
  if (!explanation) return 'none'
  if (isRunning(explanation)) return 'running'
  return explanation.status.toLowerCase()
}

/** What Skeptic dropped of the agent's output, counted, never silently gone (§7, code-refs §5.2). */
function Dropped({ explanation, unplaced }: { explanation: Explanation; unplaced: number }) {
  const parts: string[] = []
  const plural = (n: number, one: string, many: string) => `${n} ${n === 1 ? one : many}`
  if (explanation.dropped > 0) {
    parts.push(
      `${plural(explanation.dropped, 'note', 'notes')} dropped by Skeptic (outside the stories' trees, or repeated)`,
    )
  }
  if ((explanation.refsDropped ?? 0) > 0) {
    parts.push(
      `${plural(explanation.refsDropped!, 'reference', 'references')} dropped (not found in the index)`,
    )
  }
  if (unplaced > 0) parts.push(`${plural(unplaced, 'note', 'notes')} on no node of this tree`)
  if (parts.length === 0) return null
  return (
    <ul className="explain-dropped" aria-label="Dropped">
      {parts.map((p) => (
        <li key={p}>{p}</li>
      ))}
      {explanation.droppedReasons.length > 0 && (
        <li>
          <details>
            <summary>Why</summary>
            <ul>
              {/* Skeptic's words, quoting the agent's symbols: text */}
              {explanation.droppedReasons.map((r, i) => (
                <li key={i}>{revealInvisible(r)}</li>
              ))}
            </ul>
          </details>
        </li>
      )}
    </ul>
  )
}
