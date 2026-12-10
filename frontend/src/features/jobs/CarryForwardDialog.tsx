import './jobs.css'
import { Badge, Button, Dialog, formatAbsolute, Sha, useGithubUrl } from '../../ui'
import { useEnqueue, type Job, type RebaseCheck } from './api'

export interface CarryForwardDialogProps {
  open: boolean
  onClose: () => void
  pr: number
  /** The stored rebase verdict for the latest head against the reviewed head. */
  rebase?: RebaseCheck
  onQueued?: (job: Job) => void
}

const RESULTS: Record<
  RebaseCheck['result'],
  { label: string; tone: 'success' | 'attention' | 'neutral'; meaning: string }
> = {
  REBASE_ONLY: {
    label: 'Rebase only',
    tone: 'success',
    meaning: 'rebase_check.sh found the same changes at both heads',
  },
  SUBSTANTIVE: {
    label: 'Substantive changes',
    tone: 'attention',
    meaning: 'rebase_check.sh found changes beyond a rebase: re-review instead',
  },
  UNREACHABLE: {
    label: 'Could not decide',
    tone: 'neutral',
    meaning: 'rebase_check.sh could not compare the heads: sync, then re-review',
  },
}

/**
 * Carries a review to a rebase-only head with no AI (UX §3.3): says what will happen, shows the rebase verdict,
 * and queues a `CARRY_FORWARD` job. The app refuses it unless the verdict is REBASE_ONLY, in its own words.
 */
export function CarryForwardDialog({
  open,
  onClose,
  pr,
  rebase,
  onQueued,
}: CarryForwardDialogProps) {
  const githubUrl = useGithubUrl()
  const enqueue = useEnqueue()
  const result = rebase ? RESULTS[rebase.result] : undefined
  const allowed = rebase?.result === 'REBASE_ONLY'

  const confirm = () =>
    enqueue.mutate(
      { type: 'CARRY_FORWARD', pr },
      {
        onSuccess: (job) => {
          onQueued?.(job)
          onClose()
        },
      },
    )

  return (
    <Dialog open={open} onClose={onClose} title={`Carry forward #${pr}`} width="md">
      <div className="sk-form">
        <p>
          The new commits only rebase the PR, so the review still holds. Carrying it forward runs no
          AI and costs nothing:
        </p>
        <ul className="sk-plain-list">
          <li>
            a <code>human pass</code> entry in the review file keeps every finding and its
            disposition
          </li>
          <li>
            the review moves to the new head, and the linter checks the file before it is promoted
          </li>
          <li>findings are re-mapped onto the new head&apos;s lines</li>
        </ul>
        {rebase && result ? (
          <dl className="sk-facts">
            <div>
              <dt>Rebase check</dt>
              <dd>
                <Badge tone={result.tone} tooltip={result.meaning}>
                  {result.label}
                </Badge>
              </dd>
            </div>
            <div>
              <dt>Reviewed head</dt>
              <dd>
                <Sha sha={rebase.from} githubUrl={githubUrl} />
              </dd>
            </div>
            <div>
              <dt>New head</dt>
              <dd>
                <Sha sha={rebase.to} githubUrl={githubUrl} />
              </dd>
            </div>
            <div>
              <dt>Checked</dt>
              <dd>{formatAbsolute(rebase.recordedAt)}</dd>
            </div>
          </dl>
        ) : (
          <p className="sk-form-note">
            No rebase check is recorded for this head yet. Sync the PR first.
          </p>
        )}
        {enqueue.error && (
          <p role="alert" className="sk-form-error">
            {enqueue.error.message}
          </p>
        )}
        <div className="sk-form-actions">
          <Button onClick={onClose}>Cancel</Button>
          <Button
            variant="primary"
            icon="arrow-right"
            onClick={confirm}
            disabled={!allowed || enqueue.isPending}
          >
            {enqueue.isPending ? 'Queuing...' : 'Carry forward'}
          </Button>
        </div>
      </div>
    </Dialog>
  )
}
