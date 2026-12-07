import { useState, type FormEvent } from 'react'
import { SafeMarkdown } from '../review/markdown'
import { SEVERITIES, type Finding, type NewFinding, type Severity } from './api'
import { ErrorMessage } from './ErrorMessage'
import { useAddFinding } from './hooks'
import { BODY_MAX, TITLE_MAX } from './limits'

/** Where the new finding goes: a selection in the diff. */
export type Selection = NewFinding['anchor']

interface AddFindingFormProps {
  pr: number
  selection: Selection
  onAdded?: (finding: Finding) => void
  onCancel?: () => void
}

function where(selection: Selection): string {
  const { start, end } = selection.lines
  const lines = start === end ? `${start}` : `${start}-${end}`
  return `${selection.path}:${lines} (${selection.side === 'BASE' ? 'base' : 'head'})`
}

/**
 * Adds a human finding at a selection ("Add finding here", DESIGN §11.3). It stays pending until export,
 * which gives it the next free ID for its letter.
 */
export function AddFindingForm({ pr, selection, onAdded, onCancel }: AddFindingFormProps) {
  const add = useAddFinding(pr)
  const [severity, setSeverity] = useState<Severity>('WARNING')
  const [introduced, setIntroduced] = useState<NonNullable<NewFinding['introduced']>>('INTRODUCED')
  const [title, setTitle] = useState('')
  const [body, setBody] = useState('')
  const trimmed = title.trim()
  const valid = trimmed.length > 0 && trimmed.length <= TITLE_MAX && body.length <= BODY_MAX
  const badRange = selection.lines.end < selection.lines.start

  const submit = (e: FormEvent) => {
    e.preventDefault()
    if (!valid || badRange) return
    add.mutate(
      { severity, introduced, title: trimmed, body, anchor: selection },
      { onSuccess: (finding) => onAdded?.(finding) },
    )
  }

  return (
    <form className="add-finding-form" aria-label="Add finding" onSubmit={submit}>
      <div className="add-finding-where">
        Add a finding at <code>{where(selection)}</code>
      </div>
      {badRange && <div role="alert">The selection ends before it starts</div>}
      <label>
        Severity{' '}
        <select value={severity} onChange={(e) => setSeverity(e.target.value as Severity)}>
          {SEVERITIES.map((s) => (
            <option key={s} value={s}>
              {s}
            </option>
          ))}
        </select>
      </label>
      <label>
        Introduced by this PR{' '}
        <input
          type="checkbox"
          checked={introduced === 'INTRODUCED'}
          onChange={(e) => setIntroduced(e.target.checked ? 'INTRODUCED' : 'PRE_EXISTING')}
        />
      </label>
      <label>
        Title
        <input value={title} maxLength={TITLE_MAX} onChange={(e) => setTitle(e.target.value)} />
      </label>
      <label>
        Text
        <textarea value={body} maxLength={BODY_MAX} onChange={(e) => setBody(e.target.value)} />
      </label>
      {body && (
        <div className="text-preview" aria-label="Preview">
          <SafeMarkdown>{body}</SafeMarkdown>
        </div>
      )}
      <button type="submit" disabled={!valid || badRange || add.isPending}>
        Add finding
      </button>
      {onCancel && (
        <button type="button" onClick={onCancel}>
          Cancel
        </button>
      )}
      <ErrorMessage error={add.error} />
    </form>
  )
}
