import { useQueryClient } from '@tanstack/react-query'
import { useEffect, useMemo, useState } from 'react'
import {
  Button,
  formatCost,
  HumanMark,
  Icon,
  RelativeTime,
  Sha,
  SkepticMark,
  Tooltip,
} from '../../ui'
import { buildTrace, formatDuration, useJobEvents } from '../jobs'
import { ErrorMessage } from '../edits/ErrorMessage'
import { describePendingEdit } from '../edits/pending'
import { revealInvisible, SafeMarkdown } from '../review/markdown'
import type { Finding, Job, PendingEdit, Thread, ThreadMessage } from './api'
import { threadChanged, useCancelReply } from './hooks'
import { ProposalCard } from './ProposalCard'
import { closedLabel, decisionOf, summary, type EvidenceAnchor } from './proposal'

export interface ThreadViewProps {
  pr: number
  finding: Finding
  thread: Thread
  /** The PR's latest synced head: a message about another head says which. */
  head?: string
  onAnchor?: (anchor: EvidenceAnchor) => void
  blocked?: string
  /** A message to bring into view and mark, from a proposal's "From the agent's reply". */
  focusMessage?: string
}

function lineCount(text: string): number {
  return text.split('\n').length
}

/** The message's id as its element id, for "From the agent's reply". */
export function messageElementId(id: string): string {
  return `thr-msg-${id}`
}

function Author({ message }: { message: ThreadMessage }) {
  switch (message.author) {
    case 'USER':
      return (
        <>
          <HumanMark size={14} />
          {/* One local user, whom the app records as `user`: "you", whatever the id (T7-3) */}
          <span className="thr-msg-name">you</span>
        </>
      )
    case 'AGENT': {
      const tip = [
        message.costUsd !== undefined ? `Reply cost ${formatCost(message.costUsd)}` : undefined,
        message.job ? `ask job ${message.job}` : undefined,
      ]
        .filter(Boolean)
        .join(' · ')
      return (
        <>
          <SkepticMark size={14} tooltip={false} />
          <Tooltip content={tip || 'Written by the agent'}>
            <span className="thr-msg-name" tabIndex={0}>
              Skeptic
            </span>
          </Tooltip>
        </>
      )
    }
    case 'SYSTEM':
      return (
        <>
          <Icon name="gear" size={14} label="Skeptic, in its own words" />
          <span className="thr-msg-name">Skeptic</span>
        </>
      )
  }
}

/** A proposal the reply made that is no longer waiting: one line saying where it stands. */
function Decided({
  label,
  edit,
}: {
  label: string
  edit: PendingEdit | { rejectReason?: string }
}) {
  const reason = 'rejectReason' in edit ? edit.rejectReason : undefined
  return (
    <li className="thr-decided">
      <SkepticMark size={12} tooltip={false} />
      <span>{label}</span>
      {reason && <span className="thr-meta"> - {revealInvisible(reason)}</span>}
    </li>
  )
}

function MessageItem({ message, props }: { message: ThreadMessage; props: ThreadViewProps }) {
  const { pr, finding, thread, head, onAnchor, blocked, focusMessage } = props
  const other = head !== undefined && message.head !== head
  const proposals = message.proposals ?? []
  return (
    <li
      id={messageElementId(message.id)}
      className={`thr-msg thr-msg-${message.author.toLowerCase()}`}
      data-focused={focusMessage === message.id || undefined}
      tabIndex={-1}
    >
      <div className="thr-msg-head">
        <Author message={message} />
        <span className="thr-sep" aria-hidden="true">
          ·
        </span>
        <RelativeTime date={message.createdAt} className="thr-meta" />
        <span className={`thr-msg-head-sha${other ? ' thr-other-head' : ''}`}>
          <span className="thr-sep" aria-hidden="true">
            ·
          </span>
          at <Sha sha={message.head} />
          {other && <span className="sk-visually-hidden"> (not the current head)</span>}
        </span>
        {message.author !== 'USER' && message.job && (
          <Tooltip content="Open the reply's trace">
            <a
              className="thr-icon-link"
              href={`/jobs/${encodeURIComponent(message.job)}`}
              aria-label="Open the reply's trace"
            >
              <Icon name="terminal" size={12} />
            </a>
          </Tooltip>
        )}
      </div>
      <div className="thr-msg-body">
        <SafeMarkdown>{message.text}</SafeMarkdown>
      </div>
      {message.context !== undefined && (
        <details className="thr-context">
          <summary>
            Attached context ({lineCount(message.context)}{' '}
            {lineCount(message.context) === 1 ? 'line' : 'lines'}, data)
          </summary>
          <pre className="thr-context-code">
            <code>{revealInvisible(message.context)}</code>
          </pre>
        </details>
      )}
      {proposals.length > 0 && (
        <ul className="thr-msg-proposals" aria-label="Proposals of this reply">
          {proposals.map((id) => {
            const decision = decisionOf(id, thread.proposals, finding)
            switch (decision.state) {
              case 'proposed':
                return (
                  <li key={id}>
                    <ProposalCard
                      pr={pr}
                      finding={finding}
                      proposal={decision.edit}
                      onAnchor={onAnchor}
                      blocked={blocked}
                    />
                  </li>
                )
              case 'accepted':
                return (
                  <Decided
                    key={id}
                    label={`Accepted, pending export: ${summary(decision.edit)}`}
                    edit={decision.edit}
                  />
                )
              case 'closed':
                return (
                  <Decided
                    key={id}
                    label={`${closedLabel(decision.edit)}: ${describePendingEdit(decision.edit)}`}
                    edit={decision.edit}
                  />
                )
              default:
                return <Decided key={id} label="A proposal, decided since" edit={{}} />
            }
          })}
        </ul>
      )}
    </li>
  )
}

const ENDINGS = new Set([
  'succeeded',
  'failed',
  'cancelled',
  'aborted',
  'needs-attention',
  'interrupted',
  'budget-exceeded',
])

/**
 * The reply running (UX §1.4: never a spinner without numbers): turns, elapsed and cost from the job's stream, a
 * link to the live trace, and Cancel. When the stream says the job ended, the thread is read again.
 */
function RunningReply({ pr, findingKey, job }: { pr: number; findingKey: string; job: Job }) {
  const client = useQueryClient()
  const active = job.status === 'QUEUED' || job.status === 'RUNNING'
  const events = useJobEvents(job.id, undefined, active)
  const { counters } = useMemo(() => buildTrace(events), [events])
  const cancel = useCancelReply(pr, findingKey)
  const [now, setNow] = useState(() => Date.now())
  useEffect(() => {
    const timer = window.setInterval(() => setNow(Date.now()), 1000)
    return () => window.clearInterval(timer)
  }, [])
  const ended = events.some((e) => ENDINGS.has(e.type))
  useEffect(() => {
    if (ended) threadChanged(client, pr, findingKey)
  }, [ended, client, pr, findingKey])
  const started = job.startedAt ? Date.parse(job.startedAt) : undefined
  const figures = [
    job.status === 'QUEUED' ? 'queued' : undefined,
    counters.turns > 0 ? `${counters.turns} ${counters.turns === 1 ? 'turn' : 'turns'}` : undefined,
    started !== undefined ? formatDuration(Math.max(0, now - started)) : undefined,
    counters.costUsd !== undefined ? formatCost(counters.costUsd) : undefined,
  ].filter(Boolean)
  return (
    <li className="thr-msg thr-msg-running" aria-live="polite" aria-label="The agent is replying">
      <div className="thr-msg-head">
        <SkepticMark size={14} tooltip={false} />
        <span className="thr-msg-name">Skeptic</span>
        <span className="thr-running-dot" aria-hidden="true" />
        <span className="thr-meta">replying</span>
        {figures.length > 0 && <span className="thr-meta">· {figures.join(' · ')}</span>}
        <span className="thr-spacer" />
        <a className="thr-link thr-meta" href={`/jobs/${encodeURIComponent(job.id)}`}>
          Live trace
        </a>
        <Button
          size="sm"
          variant="invisible"
          icon="stop"
          disabled={cancel.isPending}
          onClick={() => cancel.mutate(job.id)}
        >
          Cancel
        </Button>
      </div>
      <ErrorMessage error={cancel.error} />
    </li>
  )
}

/**
 * The finding's conversation (THR §1), oldest first, as a review comment thread: who, when, at which head, the text
 * through `SafeMarkdown` with invisible characters shown, attached context as data, and each reply's proposals
 * under it. Then the reply running, if any.
 */
export function ThreadView(props: ThreadViewProps) {
  const { thread, pr, finding, focusMessage } = props
  useEffect(() => {
    if (!focusMessage) return
    const element = document.getElementById(messageElementId(focusMessage))
    element?.scrollIntoView?.({ block: 'nearest' })
    element?.focus({ preventScroll: true })
  }, [focusMessage])
  return (
    <div className="thr-thread">
      {thread.readOnly && (
        <p className="thr-readonly" role="note">
          <Icon name="blocked" size={12} />
          This thread is read-only: it has reached 200 messages, or its draft was discarded.
        </p>
      )}
      {thread.messages.length === 0 && !thread.running ? (
        <p className="thr-empty">
          No conversation yet. Ask the agent about this finding below: it reads the finding, its
          code and this thread, and may propose a change you accept or reject.
        </p>
      ) : (
        <ol className="thr-messages" aria-label="Messages">
          {thread.messages.map((message) => (
            <MessageItem key={message.id} message={message} props={props} />
          ))}
          {thread.running && <RunningReply pr={pr} findingKey={finding.key} job={thread.running} />}
        </ol>
      )}
    </div>
  )
}
