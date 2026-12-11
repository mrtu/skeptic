import { useEffect, useState } from 'react'
import {
  Button,
  Dialog,
  Icon,
  RelativeTime,
  SeverityBadge,
  severityLabel,
  Tooltip,
  type Severity,
} from '../../ui'
import { ErrorMessage } from '../edits/ErrorMessage'
import { FIELD_LABELS, FIELD_NAMES, fieldsOf } from '../edits/fields'
import { describePendingEdit, ORIGIN_LABELS, originOf } from '../edits/pending'
import { revealInvisible } from '../review/markdown'
import {
  RollbackPlanChanged,
  type Finding,
  type FindingEvent,
  type RollbackApplied,
  type RollbackPlan,
  type RollbackStep,
} from './api'
import {
  actorLabel,
  anchorText,
  OPERATION_LABELS,
  reopenText,
  stepField,
  type FieldDelta,
} from './describe'
import { ActorMark, FieldDeltas } from './Event'
import { useApplyRollback, usePreviewRollback } from './hooks'

export interface RollbackDialogProps {
  pr: number
  /** The finding as the page has it now: the inverse edits are shown against it. */
  finding: Finding
  /** The event to revert to, or undefined when the dialog is closed. */
  target: FindingEvent | undefined
  onClose: () => void
  /** The edits the rollback added, and how many pending edits it undid. */
  onApplied: (applied: RollbackApplied, undone: number) => void
}

/** "Add 2 pending edits", "Undo 1 pending edit", "Add 1 pending edit and undo 2": what Confirm does, in words. */
export function confirmLabel(plan: Pick<RollbackPlan, 'edits'>): string {
  const added = plan.edits.filter((s) => s.action === 'CREATE').length
  const undone = plan.edits.filter((s) => s.action === 'UNDO').length
  const edits = (n: number) => `${n} pending ${n === 1 ? 'edit' : 'edits'}`
  if (added > 0 && undone > 0) return `Add ${edits(added)} and undo ${undone}`
  if (undone > 0) return `Undo ${edits(undone)}`
  return `Add ${edits(added)}`
}

function isSeverity(value: unknown): value is Severity {
  return value === 'BLOCKER' || value === 'WARNING' || value === 'SUGGESTION' || value === 'NIT'
}

/** The field changes a CREATE step makes, against the finding as it is now. */
function stepDeltas(step: RollbackStep, finding: Finding): FieldDelta[] {
  const now = fieldsOf(finding.title, finding.body)
  const out: FieldDelta[] = []
  for (const name of FIELD_NAMES) {
    const after = stepField(step, name)
    // A reopen writes the whole stored text back: only what differs from now is put back (T7-5)
    if (after !== undefined && after !== now[name]) {
      out.push({ field: name, label: FIELD_LABELS[name], before: now[name], after, text: true })
    }
  }
  if (step.kind === 'anchor') {
    const anchor = (step.payload as Record<string, unknown> | undefined)?.anchor as
      Parameters<typeof anchorText>[0] | undefined
    const primary = finding.anchors.find((a) => a.role === 'PRIMARY') ?? finding.anchors[0]
    if (anchor && typeof anchor.path === 'string' && typeof anchor.lines?.start === 'number') {
      out.push({
        field: 'anchor',
        label: 'Anchor',
        ...(primary ? { before: anchorText(primary) } : {}),
        after: anchorText(anchor),
        text: false,
      })
    }
  }
  return out
}

/** One inverse edit of the plan, as a field diff against the finding now. Payload text is untrusted. */
function Step({ step, finding }: { step: RollbackStep; finding: Finding }) {
  if (step.action === 'UNDO') {
    const edit = finding.pendingEdits.find((e) => e.id === step.edit)
    return (
      <div className="hist-step" data-action="UNDO" data-kind={step.kind}>
        <span className="hist-step-title">Undo a pending edit made since</span>
        <span className="hist-step-detail">
          {edit
            ? `${revealInvisible(describePendingEdit(edit))} (${ORIGIN_LABELS[originOf(edit)]})`
            : `A ${step.kind} edit`}
        </span>
      </div>
    )
  }
  const payload = (step.payload ?? {}) as Record<string, unknown>
  const reason = stepField(step, 'reason')
  let title: string
  switch (step.kind) {
    case 'severity':
      title = 'Change the severity back'
      break
    case 'text':
      title = 'Put the text back'
      break
    case 'anchor':
      title = 'Move the finding back'
      break
    case 'void':
      title = 'Void the finding'
      break
    case 'reopen':
      title = reopenText(step)
      break
    default:
      title = describePendingEdit({ kind: step.kind, payload: step.payload ?? {} })
  }
  const from = isSeverity(payload.from) ? payload.from : finding.severity
  return (
    <div className="hist-step" data-action="CREATE" data-kind={step.kind}>
      <span className="hist-step-title">{title}</span>
      {step.kind === 'severity' && isSeverity(payload.severity) && (
        <div className="hist-field" data-field="severity">
          <span className="hist-field-name">Severity</span>
          <span className="hist-field-diff hist-severity">
            <SeverityBadge severity={from} />
            <Icon name="arrow-right" size={12} label="to" />
            <SeverityBadge severity={payload.severity} />
            <span className="sk-visually-hidden">
              {severityLabel(from)} to {severityLabel(payload.severity)}
            </span>
          </span>
        </div>
      )}
      <FieldDeltas deltas={stepDeltas(step, finding)} label="Fields it puts back" />
      {reason !== undefined && (
        <p className="hist-reason">
          <span className="hist-field-name">Reason</span> {revealInvisible(reason)}
        </p>
      )}
    </div>
  )
}

/** What a rollback leaves as it is (THR §5.1), said before the user confirms. */
function NotReverted() {
  return (
    <section className="hist-plan-section" aria-label="Not reverted">
      <h3 className="hist-plan-heading">Not reverted</h3>
      <ul className="hist-plan-list">
        <li>
          The history stays: the events since remain, and the rollback is recorded as an event of
          its own, which can itself be reverted.
        </li>
        <li>
          A review’s own decisions beyond this finding’s fields: its log entry, its verdict, its
          summary and other findings. The export writes a human pass that counters the decision for
          this finding, and the next re-review may decide again.
        </li>
        <li>Thread messages and proposals: they are history, not state.</li>
      </ul>
    </section>
  )
}

/**
 * "Revert to here" (THR §5.1): the plan first, from the app's preview, with each inverse edit as a field diff, what
 * it can only approximate and what it leaves as it is. Confirm sends the plan's hash, so the edits created are the
 * ones shown. A plan that moved meanwhile comes back as the new plan to look at again. Nothing is applied before
 * Confirm, and the edits wait in the pending bar for export like any edit.
 */
export function RollbackDialog({ pr, finding, target, onClose, onApplied }: RollbackDialogProps) {
  const preview = usePreviewRollback(finding.key)
  const apply = useApplyRollback(pr, finding.key)
  const [plan, setPlan] = useState<RollbackPlan>()
  const [changed, setChanged] = useState(false)
  const open = target !== undefined
  const targetId = target?.id

  useEffect(() => {
    setPlan(undefined)
    setChanged(false)
    apply.reset()
    preview.reset()
    if (targetId === undefined) return
    preview.mutate(targetId, { onSuccess: setPlan })
    // A new target, or another finding handed in (Back, `n`), starts the dialog over: a plan is never confirmed
    // against a finding it was not made for (T7-1). The hooks' own functions are stable
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [targetId, finding.key])

  const confirm = () => {
    if (!plan || !target) return
    apply.mutate(
      { to: target.id, planSha256: plan.planSha256 },
      {
        onSuccess: (applied) => {
          onApplied(applied, plan.edits.filter((s) => s.action === 'UNDO').length)
          onClose()
        },
        onError: (error) => {
          if (error instanceof RollbackPlanChanged) {
            setPlan(error.plan)
            setChanged(true)
          }
        },
      },
    )
  }

  const empty = plan !== undefined && plan.edits.length === 0
  const name = finding.fileId ?? finding.title
  const applyError = apply.error instanceof RollbackPlanChanged ? undefined : apply.error

  return (
    <Dialog
      open={open}
      onClose={onClose}
      title={`Revert ${revealInvisible(name)} to an earlier state?`}
      width="lg"
      className="hist-rollback"
      footer={
        <>
          {plan && (
            <Tooltip content={`The plan's SHA-256, sent with Confirm: ${plan.planSha256}`}>
              <span className="hist-plan-sha" tabIndex={0}>
                plan {plan.planSha256.slice(0, 7)}
              </span>
            </Tooltip>
          )}
          <Button onClick={onClose}>Cancel</Button>
          <Button variant="primary" disabled={!plan || empty || apply.isPending} onClick={confirm}>
            {plan && !empty ? confirmLabel(plan) : 'Confirm'}
          </Button>
        </>
      }
    >
      {target && (
        <p className="hist-plan-target">
          Back to the state after <strong>{OPERATION_LABELS[target.operation]}</strong>{' '}
          <RelativeTime date={target.at} /> by{' '}
          <span className="hist-actor">
            <ActorMark actor={target.actor} size={12} /> {actorLabel(target.actor)}
          </span>
          . Rollback adds edits, never rewrites history: they wait in the pending bar, with origin
          rollback, until you export them or undo them.
        </p>
      )}
      {changed && (
        <p className="hist-plan-changed" role="alert">
          <Icon name="alert" size={12} /> The finding changed since the preview. This is the new
          plan: check it, then confirm again.
        </p>
      )}
      {preview.isPending && (
        <p className="hist-empty" aria-busy="true">
          Planning the inverse edits…
        </p>
      )}
      <ErrorMessage error={preview.error} />
      {plan && (
        <>
          <section className="hist-plan-section" aria-label="Inverse edits">
            <h3 className="hist-plan-heading">
              Inverse edits <span className="sk-counter">{plan.edits.length}</span>
            </h3>
            {empty && plan.approximations.length > 0 ? (
              <p className="hist-empty">
                No edit can take the finding back to that state: see what is not exact below.
              </p>
            ) : empty ? (
              <p className="hist-empty">Nothing to revert: the finding is as that event left it.</p>
            ) : (
              <ol className="hist-plan-steps">
                {plan.edits.map((step, i) => (
                  <li key={`${step.action}-${step.kind}-${step.edit ?? i}`}>
                    <Step step={step} finding={finding} />
                  </li>
                ))}
              </ol>
            )}
          </section>
          {plan.approximations.length > 0 && (
            <section className="hist-plan-section hist-approx" aria-label="Approximations">
              <h3 className="hist-plan-heading">
                <Icon name="alert" size={12} /> Not exact
              </h3>
              <ul className="hist-plan-list">
                {plan.approximations.map((a, i) => (
                  <li key={i}>{revealInvisible(a)}</li>
                ))}
              </ul>
            </section>
          )}
          <NotReverted />
        </>
      )}
      <ErrorMessage error={applyError} />
    </Dialog>
  )
}
