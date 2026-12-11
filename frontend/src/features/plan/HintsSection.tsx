import { IconButton, SkepticMark, Tooltip } from '../../ui'
import { HINT_LABELS } from '../diff/components/ZoneList'
import { revealBidi, SafeMarkdown } from '../review/markdown'
import { fileName, HINT_ORDER, type Hint } from './model'

export interface HintsSectionProps {
  hints: readonly Hint[]
  selectedUnit?: string
  onUnit: (unit: string) => void
  onAnchor: (hint: Hint) => void
}

/**
 * The agent's hints by kind (intent, risk, question, use case, test gap), each with its unit and a jump to its anchor.
 * The text is untrusted Markdown, rendered sanitised with raw HTML shown as text (DESIGN §11.4).
 */
export function HintsSection({ hints, selectedUnit, onUnit, onAnchor }: HintsSectionProps) {
  if (hints.length === 0) return null
  const kinds = [
    ...HINT_ORDER.filter((k) => hints.some((h) => h.kind === k)),
    ...[...new Set(hints.map((h) => h.kind))].filter((k) => !HINT_ORDER.includes(k)),
  ]
  return (
    <section className="plan-section" aria-label="Hints">
      <h3 className="plan-section-title">
        Hints <span className="sk-counter">{hints.length}</span>
      </h3>
      {kinds.map((kind) => {
        const list = hints.filter((h) => h.kind === kind)
        const label = HINT_LABELS[kind] ?? kind
        return (
          <div key={kind} className="plan-hint-group">
            <h4 className="plan-hint-kind">
              {label} <span className="sk-counter">{list.length}</span>
            </h4>
            <ul className="plan-hints" aria-label={`${label} hints`}>
              {list.map((hint) => (
                <li
                  key={hint.id}
                  className="plan-hint"
                  data-dismissed={hint.state === 'dismissed' || undefined}
                  data-selected={
                    (hint.unit !== undefined && hint.unit === selectedUnit) || undefined
                  }
                >
                  <div className="plan-hint-head">
                    <SkepticMark size={12} />
                    {hint.unit && (
                      <Tooltip content={`Show unit ${hint.unit}`}>
                        <button
                          type="button"
                          className="plan-unit-ref"
                          aria-pressed={hint.unit === selectedUnit}
                          onClick={() => onUnit(hint.unit!)}
                        >
                          {hint.unit}
                        </button>
                      </Tooltip>
                    )}
                    {hint.anchor ? (
                      <>
                        <span className="plan-meta plan-hint-where">
                          {revealBidi(`${fileName(hint.anchor.path)}:${hint.anchor.lines.start}`)}
                        </span>
                        <IconButton
                          size="sm"
                          variant="invisible"
                          icon="arrow-right"
                          label={`Go to the hint's lines in ${fileName(hint.anchor.path)}`}
                          onClick={() => onAnchor(hint)}
                        />
                      </>
                    ) : (
                      <span className="plan-meta plan-hint-where">no anchor</span>
                    )}
                  </div>
                  <div className="plan-hint-text">
                    <SafeMarkdown>{hint.text}</SafeMarkdown>
                  </div>
                </li>
              ))}
            </ul>
          </div>
        )
      })}
    </section>
  )
}
