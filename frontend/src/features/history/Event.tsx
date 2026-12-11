import type { ReactNode } from 'react'
import { Button, Icon, RelativeTime, Sha, SkepticMark, Tooltip, useGithubUrl } from '../../ui'
import { CodeRefLink, type CodeRef } from '../refs'
import { revealInvisible } from '../review/markdown'
import { textDiff } from '../thread/textDiff'
import { describePendingEdit, ORIGIN_LABELS, originOf } from '../edits/pending'
import type { Actor, EventEdit, FindingEvent } from './api'
import {
  actorLabel,
  actorTitle,
  EDIT_VERBS,
  editDeltas,
  isJobActor,
  jobOf,
  markOf,
  OPERATION_LABELS,
  shortId,
  snapshotDiff,
  truncated,
  type FieldDelta,
} from './describe'

/**
 * Who acted (UX §1.5): the Skeptic mark for the agent's jobs, the person for the user, a gear for Skeptic's own
 * jobs and operations, a warning for a change nobody is recorded as having made. The tooltip says which.
 */
export function ActorMark({ actor, size = 14 }: { actor: Actor; size?: number }) {
  const title = actorTitle(actor)
  const kind = markOf(actor.kind)
  if (kind === 'agent') return <SkepticMark size={size} detail={{ job: actor.id }} />
  const icon = kind === 'user' ? 'person' : kind === 'system' ? 'gear' : 'alert'
  return (
    <Tooltip content={title}>
      <span
        role="img"
        aria-label={title}
        tabIndex={0}
        className={`sk-mark hist-mark hist-mark-${kind}`}
      >
        <Icon name={icon} size={size} />
      </span>
    </Tooltip>
  )
}

/** A link to a job's page, its id shortened, the full id in the tooltip and name. */
export function JobLink({ job, children }: { job: string; children?: ReactNode }) {
  return (
    <Tooltip content={`Open job ${job}`}>
      <a
        className="hist-link hist-job"
        href={`/jobs/${encodeURIComponent(job)}`}
        aria-label={`Open job ${job}`}
      >
        {children ?? `job ${shortId(job)}`}
      </a>
    </Tooltip>
  )
}

/** Who acted, with the mark, and the job as a link when it was one. */
export function ActorLine({ actor, job }: { actor: Actor; job?: string }) {
  const label = actorLabel(actor)
  const isJob = isJobActor(actor.kind)
  return (
    <span className={`hist-actor hist-actor-${markOf(actor.kind)}`}>
      <ActorMark actor={actor} />
      {isJob && job ? <JobLink job={job}>{label}</JobLink> : <span>{label}</span>}
      {!isJob && job && <JobLink job={job} />}
    </span>
  )
}

/** Text with its invisible characters shown, as one text node. */
function Shown({ text }: { text: string }) {
  return <>{revealInvisible(text)}</>
}

/** A value, as a code reference when it names code (a timeline anchor, REF-2). */
function Value({ text, codeRef }: { text: string; codeRef: CodeRef | undefined }) {
  if (!codeRef) return <Shown text={text} />
  return (
    <CodeRefLink codeRef={codeRef} compact what="Anchor">
      <Shown text={text} />
    </CodeRefLink>
  )
}

/** One field's change: a word diff for text, "before → after" for values, the one side an event has otherwise. */
export function FieldDeltaView({ delta }: { delta: FieldDelta }) {
  const { before, after } = delta
  let body: ReactNode
  if (before !== undefined && after !== undefined && delta.text) {
    body = textDiff(before, after).map((part, i) =>
      part.op === 'same' ? (
        <span key={i}>
          <Shown text={part.text} />
        </span>
      ) : part.op === 'del' ? (
        <del key={i}>
          <span className="sk-visually-hidden">removed: </span>
          <Shown text={part.text} />
        </del>
      ) : (
        <ins key={i}>
          <span className="sk-visually-hidden">added: </span>
          <Shown text={part.text} />
        </ins>
      ),
    )
  } else if (before !== undefined && after !== undefined) {
    body = (
      <>
        <del>
          <span className="sk-visually-hidden">was: </span>
          <Value text={before} codeRef={delta.beforeRef} />
        </del>
        <Icon name="arrow-right" size={12} label="to" />
        <ins>
          <Value text={after} codeRef={delta.afterRef} />
        </ins>
      </>
    )
  } else {
    body = (
      <span className={before !== undefined ? 'hist-gone' : undefined}>
        <Value
          text={(after ?? before)!}
          codeRef={after !== undefined ? delta.afterRef : delta.beforeRef}
        />
      </span>
    )
  }
  return (
    <div className="hist-field" data-field={delta.field}>
      <span className="hist-field-name">{delta.label}</span>
      <span className="hist-field-diff">{body}</span>
    </div>
  )
}

export function FieldDeltas({ deltas, label }: { deltas: readonly FieldDelta[]; label: string }) {
  if (deltas.length === 0) return null
  return (
    <div className="hist-change" role="group" aria-label={label}>
      {deltas.map((d) => (
        <FieldDeltaView key={d.field} delta={d} />
      ))}
    </div>
  )
}

/**
 * The edit an event names, in words and as the fields it changes, which the snapshots of an edit event cannot show
 * (wave THR review, T7-2). Its payload is untrusted: text nodes only, invisible characters shown.
 */
function EditLine({
  event,
  edit,
  showDeltas,
}: {
  event: FindingEvent
  edit: EventEdit
  showDeltas: boolean
}) {
  const verb = EDIT_VERBS[event.operation]
  const origin = originOf(edit)
  return (
    <div className="hist-edit" data-kind={edit.kind} data-origin={origin}>
      <p className="hist-note">
        {verb ? `${verb}: ` : ''}
        {describePendingEdit(edit)}
        {origin !== 'USER' && <span className="hist-origin"> ({ORIGIN_LABELS[origin]})</span>}
      </p>
      {showDeltas && (
        <FieldDeltas deltas={editDeltas(edit, event.before)} label="What the edit does" />
      )}
    </div>
  )
}

export interface EventBodyProps {
  event: FindingEvent
  /** Shows the actor on the row: the Activity view's rows, where no group header names it. */
  showActor?: boolean
  /** Before the operation: the finding it is about, as a link (the Activity view). */
  findingLink?: ReactNode
  /** Shows the thread message the event refers to. */
  onShowMessage?: (id: string) => void
  /** Shows the edit the event refers to. */
  onShowEdit?: (id: string) => void
  /** Moves to another event of the time line: a rollback's target, or the rollback of this one. */
  onGoToEvent?: (id: string) => void
  /** The ROLLBACK_REQUESTED events that reverted the finding to this one. */
  revertedBy?: readonly FindingEvent[]
  /** "Revert to here": offered on events that changed the finding's state. */
  onRevert?: (event: FindingEvent) => void
  /** Why reverting is off, when it is: the button is off, and the view says why once. */
  revertBlocked?: string
}

/**
 * One event of a finding's history: when, what in words, the change as a field diff, the reason, the head, and
 * links to the job, message and edit it came with. Reasons and snapshots are untrusted, so text nodes only.
 */
export function EventBody({
  event,
  showActor,
  findingLink,
  onShowMessage,
  onShowEdit,
  onGoToEvent,
  revertedBy = [],
  onRevert,
  revertBlocked,
}: EventBodyProps) {
  const githubUrl = useGithubUrl()
  const deltas = snapshotDiff(event.before, event.after)
  const { refs } = event
  const revertible = event.revertible === true && onRevert !== undefined
  const links: ReactNode[] = []
  if (refs.message) {
    links.push(
      onShowMessage ? (
        <button
          key="message"
          type="button"
          className="hist-link"
          onClick={() => onShowMessage(refs.message!)}
        >
          the message
        </button>
      ) : (
        <span key="message" className="hist-ref">
          message {shortId(refs.message)}
        </span>
      ),
    )
  }
  if (refs.edit) {
    links.push(
      onShowEdit ? (
        <button
          key="edit"
          type="button"
          className="hist-link"
          onClick={() => onShowEdit(refs.edit!)}
        >
          the edit
        </button>
      ) : (
        <span key="edit" className="hist-ref">
          edit {shortId(refs.edit)}
        </span>
      ),
    )
  }
  if (refs.logEntry) {
    links.push(
      <span key="log" className="hist-ref">
        log entry “<Shown text={refs.logEntry} />”
      </span>,
    )
  }
  return (
    <div className="hist-event-body">
      <div className="hist-event-line">
        <span className="hist-time">
          <RelativeTime date={event.at} />
        </span>
        {showActor && <ActorLine actor={event.actor} job={jobOf(event)} />}
        {findingLink}
        <span className="hist-op" data-operation={event.operation}>
          {OPERATION_LABELS[event.operation]}
        </span>
        {event.actor.kind === 'UNATTRIBUTED' && (
          <span className="hist-warning">
            <Icon name="alert" size={12} /> no recorded operation made this change
          </span>
        )}
        {event.head && (
          <span className="hist-head">
            at <Sha sha={event.head} githubUrl={githubUrl} />
          </span>
        )}
        {revertible && (
          <span className="hist-revert">
            <Button
              size="sm"
              variant="invisible"
              icon="history"
              disabled={revertBlocked !== undefined}
              onClick={() => onRevert?.(event)}
            >
              Revert to here
            </Button>
          </span>
        )}
      </div>
      {event.backfilled && (
        <p className="hist-note hist-backfilled">
          <Icon name="clock" size={12} /> From records before history was kept: what came before is
          not known.
        </p>
      )}
      <FieldDeltas deltas={deltas} label="What changed" />
      {event.edit && <EditLine event={event} edit={event.edit} showDeltas={deltas.length === 0} />}
      {truncated(event) && (
        <p className="hist-note">Some text was cut to keep this record small.</p>
      )}
      {event.reason !== undefined && event.reason !== '' && (
        <p className="hist-reason">
          <span className="hist-field-name">Reason</span> <Shown text={event.reason} />
        </p>
      )}
      {event.operation === 'ROLLBACK_REQUESTED' && refs.rollbackOf && (
        <p className="hist-note hist-rollback-of">
          Reverts the finding to{' '}
          {onGoToEvent ? (
            <button
              type="button"
              className="hist-link"
              onClick={() => onGoToEvent(refs.rollbackOf!)}
            >
              an earlier event
            </button>
          ) : (
            <span>event {shortId(refs.rollbackOf)}</span>
          )}
          . The events in between stay in the history.
        </p>
      )}
      {revertedBy.map((r) => (
        <p key={r.id} className="hist-note hist-reverted-by">
          <Icon name="history" size={12} /> The finding was reverted to this state{' '}
          <RelativeTime date={r.at} />.{' '}
          {onGoToEvent ? (
            <button type="button" className="hist-link" onClick={() => onGoToEvent(r.id)}>
              See the rollback
            </button>
          ) : null}
        </p>
      ))}
      {links.length > 0 && (
        <p className="hist-refs">
          {links.map((link, i) => (
            <span key={i}>
              {i > 0 && <span aria-hidden="true"> · </span>}
              {link}
            </span>
          ))}
        </p>
      )}
    </div>
  )
}
