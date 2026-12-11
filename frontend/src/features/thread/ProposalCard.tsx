import { useState, type FormEvent } from 'react'
import { Button, Dialog, Icon, SeverityBadge, SkepticMark, Tooltip } from '../../ui'
import { describeInvisible, needsLook, RULE_LABELS, type CheckItem } from '../draft/check'
import { EditError } from '../edits'
import { ErrorMessage } from '../edits/ErrorMessage'
import { describePendingEdit } from '../edits/pending'
import { revealInvisible, SafeMarkdown } from '../review/markdown'
import { problemCode, type Finding, type PendingEdit } from './api'
import { useAcceptProposal, useReaddProposal, useRejectProposal } from './hooks'
import { REJECT_REASON_MAX } from './limits'
import {
  checkProposal,
  evidenceOf,
  fieldChanges,
  movedTo,
  reasonOf,
  replacedBy,
  severityChange,
  summary,
  type CheckedField,
  type EvidenceAnchor,
} from './proposal'
import { textDiff } from './textDiff'

export interface ProposalCardProps {
  pr: number
  finding: Finding
  proposal: PendingEdit
  /** Opens an anchor in the diff (evidence, a move's target). */
  onAnchor?: (anchor: EvidenceAnchor) => void
  /** In the Proposals tab: shows the reply that made the proposal. */
  onShowMessage?: (id: string) => void
  /**
   * Set when the app takes no edits: accepting is off, and this says why. Rejecting stays, as the app's reject has
   * no such rule. A read-only thread (200 messages) changes neither: it takes no message, its proposals are still
   * decided (wave THR review, T6-7).
   */
  blocked?: string
}

/** `path:12-14`, every invisible character shown. */
export function anchorLabel(anchor: Pick<EvidenceAnchor, 'path' | 'lines'>): string {
  const { start, end } = anchor.lines
  return `${revealInvisible(anchor.path)}:${start === end ? start : `${start}-${end}`}`
}

/** `File.java:12-14`: the file name only, the full path in the tooltip. */
function shortLabel(anchor: Pick<EvidenceAnchor, 'path' | 'lines'>): string {
  const full = anchorLabel(anchor)
  return full.slice(full.lastIndexOf('/', full.lastIndexOf(':')) + 1)
}

/** A word diff of one field, every part a text node with its invisible characters shown. */
function FieldDiff({ label, before, after }: { label: string; before: string; after: string }) {
  return (
    <div className="thr-field">
      <span className="thr-field-name">{label}</span>
      <span className="thr-field-diff">
        {textDiff(before, after).map((part, i) =>
          part.op === 'same' ? (
            <span key={i}>{revealInvisible(part.text)}</span>
          ) : part.op === 'del' ? (
            <del key={i}>
              <span className="sk-visually-hidden">removed: </span>
              {revealInvisible(part.text)}
            </del>
          ) : (
            <ins key={i}>
              <span className="sk-visually-hidden">added: </span>
              {revealInvisible(part.text)}
            </ins>
          ),
        )}
      </span>
    </div>
  )
}

/** An anchor as a link into the diff: the file name and lines, the full path in its tooltip and name. */
export function AnchorLink({
  anchor,
  onAnchor,
}: {
  anchor: EvidenceAnchor
  onAnchor?: (anchor: EvidenceAnchor) => void
}) {
  const full = anchorLabel(anchor)
  if (!onAnchor) {
    return (
      <Tooltip content={full}>
        <code className="thr-anchor" tabIndex={0}>
          {shortLabel(anchor)}
        </code>
      </Tooltip>
    )
  }
  return (
    <Tooltip content={`Open ${full} in the diff`}>
      <button
        type="button"
        className="thr-anchor thr-link"
        aria-label={`Open ${full} in the diff`}
        onClick={() => onAnchor(anchor)}
      >
        <code>{shortLabel(anchor)}</code>
        <Icon name="arrow-right" size={12} />
      </button>
    </Tooltip>
  )
}

/** Before and after, by kind: severity chips, a word diff per field, anchors as links. */
function Change({
  proposal,
  finding,
  onAnchor,
}: {
  proposal: PendingEdit
  finding: Finding
  onAnchor?: (anchor: EvidenceAnchor) => void
}) {
  const fields = fieldChanges(proposal, finding)
  const evidence = evidenceOf(proposal)
  const reason = reasonOf(proposal)
  const target = movedTo(proposal)
  return (
    <div className="thr-change">
      {proposal.kind === 'severity' && (
        <div className="thr-field">
          <span className="thr-field-name">Severity</span>
          <span className="thr-severity">
            {severityChange(proposal).from && (
              <SeverityBadge severity={severityChange(proposal).from!} />
            )}
            <Icon name="arrow-right" size={12} label="to" />
            {severityChange(proposal).to && (
              <SeverityBadge severity={severityChange(proposal).to!} />
            )}
          </span>
        </div>
      )}
      {fields.map((f) => (
        <FieldDiff key={f.name} label={f.label} before={f.before} after={f.after} />
      ))}
      {target && (
        <div className="thr-field">
          <span className="thr-field-name">Anchor</span>
          <AnchorLink anchor={target} onAnchor={onAnchor} />
        </div>
      )}
      {evidence.length > 0 && (
        <div className="thr-field">
          <span className="thr-field-name">Evidence</span>
          <ul className="thr-anchors" aria-label="Evidence">
            {evidence.map((anchor, i) => (
              <li key={i}>
                <AnchorLink anchor={anchor} onAnchor={onAnchor} />
              </li>
            ))}
          </ul>
        </div>
      )}
      {reason !== undefined && (
        <div className="thr-field">
          <span className="thr-field-name">Reason</span>
          <span className="thr-field-text">{revealInvisible(reason)}</span>
        </div>
      )}
    </div>
  )
}

function shown(item: CheckItem): string {
  if (item.rule === 'invisible') return describeInvisible(item.decoded ?? item.text)
  const text = revealInvisible(item.text)
  return text.length > 120 ? `${text.slice(0, 120)}…` : text
}

/** The pre-post check's flags over the proposed text, before Accept is offered (THR §2.4). Text nodes only. */
function Flags({ checked }: { checked: CheckedField[] }) {
  if (checked.length === 0) return null
  const looks = checked.reduce((n, c) => n + needsLook(c.items).length, 0)
  const all = checked.reduce((n, c) => n + c.items.length, 0)
  return (
    <details className="thr-flags" open={looks > 0}>
      <summary>
        <Icon name={looks > 0 ? 'alert' : 'link-external'} size={12} />
        {looks > 0
          ? `${looks} ${looks === 1 ? 'thing' : 'things'} to check in the proposed text`
          : `${all} ${all === 1 ? 'link' : 'links'} in the proposed text`}
      </summary>
      <ul aria-label="Checks of the proposed text">
        {checked.flatMap((field) =>
          field.items.map((item) => (
            <li
              key={`${field.name}:${item.rule}:${item.from}`}
              className={`thr-flag thr-flag-${item.level}`}
              data-rule={item.rule}
            >
              <span className="thr-flag-rule">
                {field.name}: {RULE_LABELS[item.rule]}
              </span>{' '}
              <code>{shown(item)}</code>
              {item.target !== undefined && (
                <>
                  {' '}
                  <span className="sk-visually-hidden">Target: </span>
                  <code className="thr-flag-target">→ {revealInvisible(item.target)}</code>
                </>
              )}
              <span className="thr-flag-detail">{item.detail}</span>
            </li>
          )),
        )}
      </ul>
    </details>
  )
}

interface Confirming {
  /** What changed since the proposal was made, from the proposal or a PROPOSAL_STALE refusal. */
  changes: string[]
  stale: boolean
  replaces?: PendingEdit
}

/**
 * One proposal of the agent's (THR §3, §9): what it would change as a field diff, the rationale and evidence, what
 * changed since it was made, and the pre-post check over its text. Accept turns it into the user's pending edit,
 * after a confirmation when it is stale or replaces a pending edit of the user's. Nothing is applied without the
 * click. Every string in it is the agent's, untrusted.
 */
export function ProposalCard({
  pr,
  finding,
  proposal,
  onAnchor,
  onShowMessage,
  blocked,
}: ProposalCardProps) {
  const accept = useAcceptProposal(pr, finding.key)
  const reject = useRejectProposal(pr, finding.key)
  const readd = useReaddProposal(pr, finding)
  const [confirming, setConfirming] = useState<Confirming>()
  const [rejecting, setRejecting] = useState(false)
  const [reason, setReason] = useState('')
  const replaces = replacedBy(proposal, finding)
  const checked = checkProposal(proposal)
  const busy = accept.isPending || reject.isPending || readd.isPending
  const title = summary(proposal)
  const stale = proposal.stale === true
  const off = blocked !== undefined

  const send = (confirmStale: boolean) =>
    accept.mutate(
      { id: proposal.id, confirmStale },
      {
        onSuccess: () => setConfirming(undefined),
        onError: (error) => {
          // The finding changed since the page read it: confirm with what changed, then accept again
          if (problemCode(error) === 'PROPOSAL_STALE' && error instanceof EditError) {
            setConfirming({ changes: error.errors, stale: true, replaces })
            accept.reset()
          } else {
            setConfirming(undefined)
          }
        },
      },
    )

  const onAccept = () => {
    if (stale || replaces) {
      setConfirming({ changes: proposal.staleChanges ?? [], stale, replaces })
    } else {
      send(false)
    }
  }

  const onReject = (event: FormEvent) => {
    event.preventDefault()
    const trimmed = reason.trim()
    reject.mutate(
      { id: proposal.id, ...(trimmed ? { reason: trimmed } : {}) },
      { onSuccess: () => setRejecting(false) },
    )
  }

  const decided = problemCode(accept.error ?? reject.error) === 'PROPOSAL_DECIDED'
  // The accept said the linter takes no closed id back: the way out is a new finding (T6-2)
  const needsNewId = problemCode(accept.error) === 'REOPEN_NEEDS_NEW_ID'
  const id = finding.fileId ?? finding.key

  return (
    <article
      className="thr-proposal"
      data-stale={stale || undefined}
      aria-label={`Proposal: ${title}`}
      data-proposal={proposal.id}
    >
      <header className="thr-proposal-head">
        <SkepticMark size={14} detail={{ job: proposal.proposedBy }} />
        <span className="thr-proposal-title">
          <span className="thr-proposal-by">Proposed by the agent:</span> {title}
        </span>
        {stale && (
          <span className="thr-stale-badge">
            <Icon name="alert" size={12} />
            finding changed since
          </span>
        )}
      </header>

      <Change proposal={proposal} finding={finding} onAnchor={onAnchor} />

      {proposal.rationale && (
        <div className="thr-rationale">
          <span className="thr-field-name">Rationale</span>
          <div className="thr-rationale-text">
            <SafeMarkdown>{proposal.rationale}</SafeMarkdown>
          </div>
        </div>
      )}

      {stale && (
        <div className="thr-stale" role="note">
          <strong>The finding changed since this was proposed.</strong>
          {(proposal.staleChanges ?? []).length > 0 && (
            <ul aria-label="What changed since">
              {proposal.staleChanges!.map((c, i) => (
                <li key={i}>{revealInvisible(c)}</li>
              ))}
            </ul>
          )}
        </div>
      )}

      <Flags checked={checked} />

      {off && (
        <p className="thr-replaces" role="note">
          {blocked}
        </p>
      )}

      {replaces && !off && (
        <p className="thr-replaces">
          {proposal.kind === 'text'
            ? 'Accepting applies it over your pending text edit.'
            : `Accepting replaces your pending edit: ${describePendingEdit(replaces)}.`}
        </p>
      )}

      {rejecting ? (
        <form className="thr-reject" onSubmit={onReject} aria-label="Reject the proposal">
          <label className="thr-reject-label">
            Reason (optional)
            <textarea
              value={reason}
              maxLength={REJECT_REASON_MAX}
              rows={2}
              autoFocus
              onChange={(e) => setReason(e.target.value)}
              onKeyDown={(e) => {
                if (e.key === 'Escape') {
                  e.stopPropagation()
                  setRejecting(false)
                }
              }}
            />
          </label>
          <span className="thr-actions">
            <Button size="sm" onClick={() => setRejecting(false)}>
              Cancel
            </Button>
            <Button type="submit" size="sm" variant="danger" disabled={busy}>
              Reject
            </Button>
          </span>
        </form>
      ) : (
        <footer className="thr-proposal-foot">
          {onShowMessage && proposal.message && (
            <button
              type="button"
              className="thr-link thr-meta"
              onClick={() => onShowMessage(proposal.message!)}
            >
              From the agent's reply
            </button>
          )}
          <span className="thr-spacer" />
          <Button size="sm" disabled={busy} onClick={() => setRejecting(true)}>
            Reject…
          </Button>
          {!off && (
            <Tooltip content="It becomes your pending edit, exported with the others">
              <Button size="sm" variant="primary" disabled={busy} onClick={onAccept}>
                {stale ? 'Accept…' : 'Accept'}
              </Button>
            </Tooltip>
          )}
        </footer>
      )}

      {decided ? (
        <p role="alert" className="thr-error">
          This proposal was already decided. The thread shows where it stands now.
        </p>
      ) : needsNewId ? (
        <div role="alert" className="thr-error thr-readd">
          <p>
            The skill’s linter does not take {revealInvisible(id)} back under its id. Add it again
            as a new finding instead: its What starts “Reopens {revealInvisible(id)}.”, and this
            proposal is closed.
          </p>
          <Button
            size="sm"
            variant="primary"
            disabled={busy || off || finding.anchors.length === 0}
            onClick={() => readd.mutate(proposal)}
          >
            Re-add as a new finding
          </Button>
          <ErrorMessage error={readd.error} />
        </div>
      ) : (
        <>
          <ErrorMessage error={accept.error} />
          <ErrorMessage error={reject.error} />
        </>
      )}

      <Dialog
        open={confirming !== undefined}
        onClose={() => setConfirming(undefined)}
        title="Accept the agent's proposal?"
        width="sm"
        footer={
          <>
            <Button size="sm" onClick={() => setConfirming(undefined)}>
              Cancel
            </Button>
            <Button
              size="sm"
              variant="primary"
              disabled={busy}
              onClick={() => send(confirming?.stale === true)}
            >
              {confirming?.stale ? 'Accept anyway' : 'Accept'}
            </Button>
          </>
        }
      >
        <p className="thr-confirm-title">{title}</p>
        {confirming?.stale && (
          <>
            <p>The finding changed since the agent proposed this:</p>
            <ul className="thr-confirm-list" aria-label="What changed since">
              {(confirming.changes.length > 0
                ? confirming.changes
                : ['The app did not say what changed.']
              ).map((c, i) => (
                <li key={i}>{revealInvisible(c)}</li>
              ))}
            </ul>
          </>
        )}
        {confirming?.replaces && (
          <p>
            {proposal.kind === 'text'
              ? `It is applied over your pending text edit (${describePendingEdit(confirming.replaces)}).`
              : `It replaces your pending edit: ${describePendingEdit(confirming.replaces)}.`}
          </p>
        )}
        <p className="thr-meta">
          It becomes your pending edit. Nothing is exported until you export.
        </p>
      </Dialog>
    </article>
  )
}
