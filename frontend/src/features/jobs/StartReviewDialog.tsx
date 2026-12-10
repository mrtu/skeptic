import './jobs.css'
import { useId, useMemo, useState, type FormEvent } from 'react'
import { Button, Dialog, formatCost, Sha, useGithubUrl } from '../../ui'
import { useEnqueue, useReviewHistory, useReviewSettings, type Job, type ReviewRun } from './api'

/** Efforts the app takes (`ReviewSettings.EFFORTS`). */
export const EFFORTS = ['low', 'medium', 'high', 'xhigh', 'max'] as const

/** The longest context, in characters after trimming (UX §3.5, `NewJob.params`). */
export const CONTEXT_LIMIT = 2000

/** What a review costs when the PR has no run to go by (UX §1.4). */
const TYPICAL_COST = 'about $3-8'

export interface StartReviewDialogProps {
  open: boolean
  onClose: () => void
  pr: number
  /** The latest synced head: the one the review will read. */
  head?: string
  /** A re-review says so in its title and button. */
  rereview?: boolean
  /** The last run, whose model and effort are the defaults. */
  lastRun?: ReviewRun
  onStarted?: (job: Job) => void
}

/** Characters as the app counts them: code points, after trimming. */
export function contextLength(text: string): number {
  return [...text.trim()].length
}

/** The cost range of the PR's earlier runs, or the typical range. */
export function estimateCost(runs: readonly ReviewRun[] | undefined): string {
  const costs = (runs ?? [])
    .filter((r) => r.source === 'SKEPTIC' && r.kind !== 'CARRY_FORWARD' && r.costUsd !== undefined)
    .map((r) => r.costUsd as number)
    .filter((c) => c > 0)
  if (costs.length === 0) return TYPICAL_COST
  const low = Math.min(...costs)
  const high = Math.max(...costs)
  return low === high
    ? `about ${formatCost(low)}, as the last run`
    : `${formatCost(low)}-${formatCost(high)}, as earlier runs`
}

/**
 * Starts a review with options (UX §4.4, R4): the model and effort, defaults from the last run, and the user's
 * context for this review. It reaches the agent through the addendum. A refusal shows the app's own text.
 */
export function StartReviewDialog({
  open,
  onClose,
  pr,
  head,
  rereview = false,
  lastRun,
  onStarted,
}: StartReviewDialogProps) {
  return (
    <Dialog
      open={open}
      onClose={onClose}
      title={`${rereview ? 'Re-review' : 'Review'} #${pr}`}
      width="md"
    >
      {open && (
        <StartReviewForm
          pr={pr}
          head={head}
          rereview={rereview}
          lastRun={lastRun}
          onClose={onClose}
          onStarted={onStarted}
        />
      )}
    </Dialog>
  )
}

function StartReviewForm({
  pr,
  head,
  rereview,
  lastRun,
  onClose,
  onStarted,
}: Omit<StartReviewDialogProps, 'open'>) {
  const history = useReviewHistory(pr)
  const githubUrl = useGithubUrl()
  const enqueue = useEnqueue()
  const settings = useReviewSettings()
  const ids = { model: useId(), effort: useId(), context: useId(), count: useId() }
  // The last run's choice is the default while the app still takes it
  const allowed = (list: string[] | undefined, value: string | undefined) =>
    value && (!list || list.includes(value)) ? value : ''
  const [model, setModel] = useState(allowed(settings.models, lastRun?.model))
  const [effort, setEffort] = useState(allowed(settings.efforts, lastRun?.effort))
  const [context, setContext] = useState('')
  const length = contextLength(context)
  const over = length > CONTEXT_LIMIT

  // The models the app allows (`Meta.reviewModels`, U7-3), else the ones the PR's runs used
  const models = useMemo(() => {
    if (settings.models) return settings.models
    const seen = new Set<string>()
    for (const run of [lastRun, ...(history.data ?? [])]) if (run?.model) seen.add(run.model)
    return [...seen]
  }, [settings.models, history.data, lastRun])
  const efforts = settings.efforts ?? EFFORTS
  const defaultModel = settings.models?.[0]
  const defaultEffort = settings.efforts?.[0]

  const submit = (event: FormEvent) => {
    event.preventDefault()
    if (over || enqueue.isPending) return
    const params: Record<string, string> = {}
    if (model) params.model = model
    if (effort) params.effort = effort
    if (context.trim()) params.context = context.trim()
    enqueue.mutate(
      { type: 'REVIEW', pr, params },
      {
        onSuccess: (job) => {
          onStarted?.(job)
          onClose()
        },
      },
    )
  }

  return (
    <form className="sk-form" onSubmit={submit}>
      <div className="sk-form-row">
        <div className="sk-field">
          <label htmlFor={ids.model}>Model</label>
          <select id={ids.model} value={model} onChange={(e) => setModel(e.target.value)}>
            <option value="">
              {defaultModel ? `App default (${defaultModel})` : 'App default'}
            </option>
            {models.map((m) => (
              <option key={m} value={m}>
                {m}
              </option>
            ))}
          </select>
        </div>
        <div className="sk-field">
          <label htmlFor={ids.effort}>Effort</label>
          <select id={ids.effort} value={effort} onChange={(e) => setEffort(e.target.value)}>
            <option value="">
              {defaultEffort ? `App default (${defaultEffort})` : 'App default'}
            </option>
            {efforts.map((e) => (
              <option key={e} value={e}>
                {e}
              </option>
            ))}
          </select>
        </div>
      </div>
      <div className="sk-field">
        <label htmlFor={ids.context}>Context for this review</label>
        <textarea
          id={ids.context}
          rows={5}
          value={context}
          placeholder="A question, a focus or a known issue. The agent reads it as guidance."
          aria-describedby={ids.count}
          aria-invalid={over || undefined}
          onChange={(e) => setContext(e.target.value)}
        />
        <span id={ids.count} className="sk-field-hint sk-num" data-over={over || undefined}>
          {length.toLocaleString('en-GB')} / {CONTEXT_LIMIT.toLocaleString('en-GB')} characters
        </span>
      </div>
      <dl className="sk-facts">
        <div>
          <dt>Head</dt>
          <dd>{head ? <Sha sha={head} githubUrl={githubUrl} /> : 'the latest synced head'}</dd>
        </div>
        <div>
          <dt>Estimated cost</dt>
          <dd>{history.isLoading ? '...' : estimateCost(history.data)}</dd>
        </div>
        {settings.budgetUsd !== undefined && (
          <div>
            <dt>Budget per call</dt>
            <dd className="sk-num">{formatCost(settings.budgetUsd)}</dd>
          </div>
        )}
        {rereview && (
          <div>
            <dt>Runs so far</dt>
            <dd className="sk-num">{history.data?.length ?? '...'}</dd>
          </div>
        )}
      </dl>
      {enqueue.error && (
        <p role="alert" className="sk-form-error">
          {enqueue.error.message}
        </p>
      )}
      <div className="sk-form-actions">
        <Button onClick={onClose}>Cancel</Button>
        <Button type="submit" variant="primary" icon="play" disabled={over || enqueue.isPending}>
          {enqueue.isPending ? 'Starting...' : rereview ? 'Start re-review' : 'Start review'}
        </Button>
      </div>
    </form>
  )
}
