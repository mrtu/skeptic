import { useState, type FormEvent } from 'react'
import { Button, HumanMark, Icon, SkepticMark } from '../../ui'
import { SEVERITIES, type Finding, type PendingEdit, type Severity } from './api'
import { ErrorMessage } from './ErrorMessage'
import { changed, fieldsOf, payload, problems, type FieldName, type SkillFields } from './fields'
import { useEditFinding } from './hooks'
import {
  canAccept,
  canVoid,
  describePendingEdit,
  ORIGIN_LABELS,
  originOf,
  pendingOf,
} from './pending'
import { REASON_MAX } from './limits'
import { LapsedEdits } from './PendingEditsBar'
import { SkillFieldInputs } from './SkillFieldInputs'
import './edits.css'

interface FindingActionsProps {
  pr: number
  finding: Finding
  /** Set when the app takes no edits (the linter can't check a human pass yet). Says why, as text. */
  blocked?: string
}

type Mode = 'idle' | 'void' | 'edit' | 'accept'

/**
 * Human edits of one finding (DESIGN §7.8, §11.2): accept a draft, void with a reason, change severity, edit
 * the skill's fields. Each is stored as a pending edit until export, and the pending edits are listed here.
 */
export function FindingActions({ pr, finding, blocked }: FindingActionsProps) {
  const edit = useEditFinding(pr, finding.key)
  const [mode, setMode] = useState<Mode>('idle')
  const busy = edit.isPending || blocked !== undefined

  const run = (body: Parameters<typeof edit.mutate>[0]) =>
    edit.mutate(body, { onSuccess: () => setMode('idle') })

  return (
    <section className="finding-actions" aria-label="Edit finding">
      <PendingList finding={finding} />
      <LapsedEdits edits={finding.closedEdits ?? []} />

      {blocked !== undefined && (
        <div role="status" className="edits-blocked">
          {blocked}
        </div>
      )}

      <div className="finding-actions-row">
        {canAccept(finding) && mode !== 'accept' && (
          <Button size="sm" disabled={busy} onClick={() => setMode('accept')}>
            Accept
          </Button>
        )}

        <label>
          Severity{' '}
          <select
            value={finding.severity}
            disabled={busy}
            onChange={(e) => {
              const severity = e.target.value as Severity
              if (severity !== finding.severity) run({ severity })
            }}
          >
            {SEVERITIES.map((s) => (
              <option key={s} value={s}>
                {s}
              </option>
            ))}
          </select>
        </label>

        {canVoid(finding) && mode !== 'void' && (
          <Button size="sm" disabled={busy} onClick={() => setMode('void')}>
            Void
          </Button>
        )}
        {mode !== 'edit' && (
          <Button size="sm" disabled={busy} onClick={() => setMode('edit')}>
            Edit
          </Button>
        )}
      </div>

      {mode === 'void' && (
        <VoidForm
          busy={busy}
          onCancel={() => setMode('idle')}
          onSubmit={(reason) => run({ void: { reason } })}
        />
      )}
      {mode === 'edit' && (
        <FieldsForm
          label="Edit finding text"
          submit="Save"
          finding={finding}
          busy={busy}
          onCancel={() => setMode('idle')}
          onSubmit={(before, after) => {
            const text = changed(before, after)
            if (Object.keys(text).length > 0) run({ text })
          }}
          onlyChanged
        />
      )}
      {mode === 'accept' && (
        <FieldsForm
          label="Accept draft"
          submit="Confirm accept"
          finding={finding}
          busy={busy}
          onCancel={() => setMode('idle')}
          onSubmit={(_, after) => run({ accept: payload(after) })}
        />
      )}

      <ErrorMessage error={edit.error} />
    </section>
  )
}

/** Who started a pending edit: the user, the agent's proposal the user accepted, or a rollback (THR §3.1). */
function OriginNote({ edit }: { edit: PendingEdit }) {
  const origin = originOf(edit)
  return (
    <span className={`edit-origin edit-origin-${origin.toLowerCase()}`} data-origin={origin}>
      {origin === 'AGENT_PROPOSAL' ? (
        <SkepticMark size={12} detail={{ job: edit.proposedBy }} />
      ) : origin === 'USER' ? (
        <HumanMark size={12} tooltip={false} />
      ) : (
        <Icon name="history" size={12} />
      )}
      {ORIGIN_LABELS[origin]}
    </span>
  )
}

function PendingList({ finding }: { finding: Finding }) {
  const pending = pendingOf(finding)
  if (pending.length === 0) return null
  return (
    <div className="pending-edits">
      <strong>Pending until export</strong>
      <ul aria-label="Pending edits">
        {pending.map((e) => (
          <li key={e.id}>
            <span>{describePendingEdit(e)}</span> <OriginNote edit={e} />
          </li>
        ))}
      </ul>
    </div>
  )
}

function VoidForm(props: {
  busy: boolean
  onCancel: () => void
  onSubmit: (reason: string) => void
}) {
  const [reason, setReason] = useState('')
  const trimmed = reason.trim()
  const valid = trimmed.length > 0 && trimmed.length <= REASON_MAX

  const submit = (e: FormEvent) => {
    e.preventDefault()
    if (valid) props.onSubmit(trimmed)
  }

  return (
    <form className="void-form" onSubmit={submit}>
      <label>
        Reason for voiding
        <textarea
          value={reason}
          maxLength={REASON_MAX}
          onChange={(e) => setReason(e.target.value)}
        />
      </label>
      <Button type="submit" size="sm" variant="primary" disabled={!valid || props.busy}>
        Confirm void
      </Button>
      <Button size="sm" onClick={props.onCancel}>
        Cancel
      </Button>
    </form>
  )
}

/**
 * The skill's fields of the finding, filled from its block in the review file. A draft has no block yet, so
 * only its title is filled.
 */
function FieldsForm(props: {
  label: string
  submit: string
  finding: Finding
  busy: boolean
  /** An edit: only the fields that changed are sent, so only they are checked, and nothing changed is no edit. */
  onlyChanged?: boolean
  onCancel: () => void
  onSubmit: (before: SkillFields, after: SkillFields) => void
}) {
  const [before] = useState(() => fieldsOf(props.finding.title, props.finding.body))
  const [fields, setFields] = useState(before)
  const edited = Object.keys(changed(before, fields)) as FieldName[]
  const missing = problems(fields, props.finding.severity, props.onlyChanged ? edited : undefined)
  const unchanged = edited.length === 0
  const disabled = missing.length > 0 || props.busy || (props.onlyChanged === true && unchanged)

  const submit = (e: FormEvent) => {
    e.preventDefault()
    if (!disabled) props.onSubmit(before, fields)
  }

  return (
    <form className="fields-form" aria-label={props.label} onSubmit={submit}>
      <SkillFieldInputs
        value={fields}
        onChange={setFields}
        failureOptional={props.finding.severity === 'NIT'}
      />
      {missing.length > 0 && (
        <ul className="fields-missing" aria-label="Missing fields">
          {missing.map((m) => (
            <li key={m}>{m}</li>
          ))}
        </ul>
      )}
      <Button type="submit" size="sm" variant="primary" disabled={disabled}>
        {props.submit}
      </Button>
      <Button size="sm" onClick={props.onCancel}>
        Cancel
      </Button>
    </form>
  )
}
