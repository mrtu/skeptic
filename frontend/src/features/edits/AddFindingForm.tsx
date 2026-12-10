import { useState, type FormEvent } from 'react'
import { Button } from '../../ui'
import { SEVERITIES, type Finding, type NewFinding, type Severity } from './api'
import { ErrorMessage } from './ErrorMessage'
import { EMPTY_FIELDS, payload, problems, whereOf, type SkillFields } from './fields'
import { useAddFinding } from './hooks'
import { SkillFieldInputs } from './SkillFieldInputs'
import './edits.css'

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
 * Adds a human finding at a selection ("Add finding here", DESIGN §11.3), in the skill's fields. It stays
 * pending until export, which gives it the next free ID for its letter.
 */
export function AddFindingForm({ pr, selection, onAdded, onCancel }: AddFindingFormProps) {
  const add = useAddFinding(pr)
  const [severity, setSeverity] = useState<Severity>('WARNING')
  const [introduced, setIntroduced] = useState<NonNullable<NewFinding['introduced']>>('INTRODUCED')
  const [fields, setFields] = useState<SkillFields>({
    ...EMPTY_FIELDS,
    where: whereOf(selection.path, selection.lines.start, selection.lines.end),
  })
  const missing = problems(fields, severity)
  const badRange = selection.lines.end < selection.lines.start

  const submit = (e: FormEvent) => {
    e.preventDefault()
    if (missing.length > 0 || badRange) return
    add.mutate(
      { severity, introduced, ...payload(fields), anchor: selection },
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
      <SkillFieldInputs value={fields} onChange={setFields} failureOptional={severity === 'NIT'} />
      <Button
        type="submit"
        size="sm"
        variant="primary"
        disabled={missing.length > 0 || badRange || add.isPending}
      >
        Add finding
      </Button>
      {onCancel && (
        <Button size="sm" onClick={onCancel}>
          Cancel
        </Button>
      )}
      <ErrorMessage error={add.error} />
    </form>
  )
}
