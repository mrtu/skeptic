import { useState, type FormEvent } from 'react'
import { SafeMarkdown } from '../review/markdown'
import { SEVERITIES, type Finding, type Severity } from './api'
import { ErrorMessage } from './ErrorMessage'
import { useEditFinding } from './hooks'
import { canAccept, canVoid, describePendingEdit } from './pending'
import { BODY_MAX, REASON_MAX, TITLE_MAX } from './limits'

interface FindingActionsProps {
  pr: number
  finding: Finding
}

type Mode = 'idle' | 'void' | 'edit'

/**
 * Human edits of one finding (DESIGN §7.8, §11.2): accept a draft, void with a reason, change severity, edit
 * title and text. Each is stored as a pending edit until export, and the pending edits are listed here.
 */
export function FindingActions({ pr, finding }: FindingActionsProps) {
  const edit = useEditFinding(pr, finding.key)
  const [mode, setMode] = useState<Mode>('idle')
  const busy = edit.isPending

  const run = (body: Parameters<typeof edit.mutate>[0]) =>
    edit.mutate(body, { onSuccess: () => setMode('idle') })

  return (
    <section className="finding-actions" aria-label="Edit finding">
      <PendingList finding={finding} />

      <div className="finding-actions-row">
        {canAccept(finding) && (
          <button type="button" disabled={busy} onClick={() => run({ accept: true })}>
            Accept
          </button>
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
          <button type="button" disabled={busy} onClick={() => setMode('void')}>
            Void
          </button>
        )}
        {mode !== 'edit' && (
          <button type="button" disabled={busy} onClick={() => setMode('edit')}>
            Edit
          </button>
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
        <TextForm
          finding={finding}
          busy={busy}
          onCancel={() => setMode('idle')}
          onSubmit={(title, body) => run({ text: { title, body } })}
        />
      )}

      <ErrorMessage error={edit.error} />
    </section>
  )
}

function PendingList({ finding }: { finding: Finding }) {
  if (finding.pendingEdits.length === 0) return null
  return (
    <div className="pending-edits">
      <strong>Pending until export</strong>
      <ul aria-label="Pending edits">
        {finding.pendingEdits.map((e) => (
          <li key={e.id}>{describePendingEdit(e)}</li>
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
      <button type="submit" disabled={!valid || props.busy}>
        Confirm void
      </button>
      <button type="button" onClick={props.onCancel}>
        Cancel
      </button>
    </form>
  )
}

function TextForm(props: {
  finding: Finding
  busy: boolean
  onCancel: () => void
  onSubmit: (title: string, body: string) => void
}) {
  const [title, setTitle] = useState(props.finding.title)
  const [body, setBody] = useState(props.finding.body ?? '')
  const trimmed = title.trim()
  const valid = trimmed.length > 0 && trimmed.length <= TITLE_MAX && body.length <= BODY_MAX
  const unchanged = trimmed === props.finding.title && body === (props.finding.body ?? '')

  const submit = (e: FormEvent) => {
    e.preventDefault()
    if (valid && !unchanged) props.onSubmit(trimmed, body)
  }

  return (
    <form className="text-form" onSubmit={submit}>
      <label>
        Title
        <input value={title} maxLength={TITLE_MAX} onChange={(e) => setTitle(e.target.value)} />
      </label>
      <label>
        Text
        <textarea value={body} maxLength={BODY_MAX} onChange={(e) => setBody(e.target.value)} />
      </label>
      <div className="text-preview" aria-label="Preview">
        <SafeMarkdown>{body}</SafeMarkdown>
      </div>
      <button type="submit" disabled={!valid || unchanged || props.busy}>
        Save
      </button>
      <button type="button" onClick={props.onCancel}>
        Cancel
      </button>
    </form>
  )
}
