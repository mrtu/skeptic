import { FIELD_LABELS, FIELD_NAMES, type SkillFields } from './fields'
import { LINE_MAX, TITLE_MAX } from './limits'

interface SkillFieldInputsProps {
  value: SkillFields
  onChange: (value: SkillFields) => void
  /** Failure may be left blank, for a nitpick. */
  failureOptional: boolean
}

/**
 * The skill's fields of a finding, one single-line input each (DESIGN §7.8). They become the finding's heading
 * and its Where, What, Failure and Rule lines in the review file, so each is one line.
 */
export function SkillFieldInputs({ value, onChange, failureOptional }: SkillFieldInputsProps) {
  return (
    <fieldset className="skill-fields">
      {FIELD_NAMES.map((name) => (
        <label key={name}>
          {FIELD_LABELS[name]}
          {name === 'failure' && failureOptional ? ' (optional for a nitpick)' : ''}
          <input
            name={name}
            aria-label={FIELD_LABELS[name]}
            value={value[name]}
            maxLength={name === 'title' ? TITLE_MAX : LINE_MAX}
            onChange={(e) => onChange({ ...value, [name]: e.target.value })}
          />
        </label>
      ))}
    </fieldset>
  )
}
