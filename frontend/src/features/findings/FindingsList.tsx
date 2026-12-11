import { Fragment, useEffect, useRef, type KeyboardEvent, type ReactNode } from 'react'
import type { components } from '../../api/schema'
import { Icon, OriginMark, SEVERITY_TONES } from '../../ui'
import { revealBidi } from '../review/markdown'
import { ORIGIN, SEVERITY_ORDER, STATUS } from '../review/components'

type Finding = components['schemas']['Finding']
type Severity = components['schemas']['Severity']

export interface FindingsListProps {
  findings: readonly Finding[]
  selectedKey?: string
  onSelectFinding: (key: string) => void
  /** Opens the selected finding on Enter. Without it Enter stays with the row's button. */
  onOpenFinding?: (key: string) => void
  /** The row slot: what a feature adds to each row, after its button and before its mark (a thread mark, say). */
  renderRowEnd?: (finding: Finding) => ReactNode
  /** Shown under the selected finding: its panel and actions. */
  renderDetail?: (finding: Finding) => ReactNode
}

const GROUP_NAMES: Record<Severity, string> = {
  BLOCKER: 'Blockers',
  WARNING: 'Warnings',
  SUGGESTION: 'Suggestions',
  NIT: 'Nits',
}

const SEVERITY_ICONS = {
  BLOCKER: 'x-circle',
  WARNING: 'alert',
  SUGGESTION: 'light-bulb',
  NIT: 'dot',
} as const

/**
 * The findings grouped by severity with a count per group (UX §1.1). Each row keeps its id, title and status apart,
 * and carries the Skeptic mark for the agent's findings, the person for the user's, both once the user edited one
 * (UX §1.5). Titles and ids are untrusted text. Features add to a row through `renderRowEnd`, never by copying it.
 */
export function FindingsList({
  findings,
  selectedKey,
  onSelectFinding,
  onOpenFinding,
  renderRowEnd,
  renderDetail,
}: FindingsListProps) {
  const selectedRow = useRef<HTMLLIElement>(null)
  // The selected finding stays in view when it changes from elsewhere (a zone, `n`, a link)
  useEffect(() => {
    selectedRow.current?.scrollIntoView?.({ block: 'nearest' })
  }, [selectedKey])

  if (findings.length === 0) {
    return null
  }
  return (
    <div className="findings-list">
      {SEVERITY_ORDER.map((severity) => {
        const group = findings.filter((f) => f.severity === severity)
        if (group.length === 0) return null
        return (
          <section
            key={severity}
            className={`severity-group sk-tone-${SEVERITY_TONES[severity]}`}
            aria-label={GROUP_NAMES[severity]}
          >
            <h3 className="severity-group-title">
              <Icon name={SEVERITY_ICONS[severity]} size={12} />
              {GROUP_NAMES[severity]}
              <span className="sk-counter">{group.length}</span>
            </h3>
            <ul className="finding-rows">
              {group.map((finding) => {
                const selected = selectedKey === finding.key
                const edited = finding.pendingEdits.length > 0
                const onKeyDown = onOpenFinding
                  ? (event: KeyboardEvent) => {
                      // Enter on the selected row opens it, as a second click would close it
                      if (event.key === 'Enter' && selected && !event.metaKey && !event.ctrlKey) {
                        event.preventDefault()
                        onOpenFinding(finding.key)
                      }
                    }
                  : undefined
                return (
                  <Fragment key={finding.key}>
                    <li
                      ref={selected ? selectedRow : undefined}
                      className={`finding-row${selected ? ' selected' : ''} status-${finding.status.toLowerCase()}`}
                      data-finding-key={finding.key}
                    >
                      <button
                        type="button"
                        className="finding-row-button"
                        aria-expanded={renderDetail ? selected : undefined}
                        aria-pressed={renderDetail ? undefined : selected}
                        onClick={() => onSelectFinding(finding.key)}
                        onKeyDown={onKeyDown}
                      >
                        {finding.fileId && (
                          <span className="finding-row-id">{revealBidi(finding.fileId)}</span>
                        )}
                        <span className="finding-row-title">{revealBidi(finding.title)}</span>
                        <span className="finding-row-status">{STATUS[finding.status]}</span>
                        <span className="sk-visually-hidden">
                          {ORIGIN[finding.origin]}
                          {edited ? ', edited by you' : ''}
                        </span>
                      </button>
                      {renderRowEnd?.(finding)}
                      <OriginMark origin={finding.origin} edited={edited} size={14} />
                    </li>
                    {selected && renderDetail && (
                      <li className="finding-detail">{renderDetail(finding)}</li>
                    )}
                  </Fragment>
                )
              })}
            </ul>
          </section>
        )
      })}
    </div>
  )
}
