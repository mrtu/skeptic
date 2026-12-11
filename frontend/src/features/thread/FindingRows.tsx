import { Fragment, useEffect, useRef, type KeyboardEvent, type ReactNode } from 'react'
import { Icon, OriginMark, SEVERITY_TONES, Tooltip } from '../../ui'
import { ORIGIN, SEVERITY_ORDER, STATUS } from '../review/components'
import { revealBidi } from '../review/markdown'
import type { Finding } from './api'
import './thread.css'

type Severity = Finding['severity']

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

/** "3 messages, 1 proposal waiting", for a row's thread mark and its accessible name. */
export function describeThread(finding: Finding): string {
  const messages = finding.threadSize ?? 0
  const proposals = finding.proposals?.length ?? 0
  const parts = [
    `${messages} ${messages === 1 ? 'message' : 'messages'}`,
    ...(proposals > 0
      ? [`${proposals} ${proposals === 1 ? 'proposal' : 'proposals'} waiting`]
      : []),
  ]
  return parts.join(', ')
}

/**
 * A row's thread mark: the message count, and a dot while the agent's proposals wait for the user. A click opens the
 * finding with its thread. Nothing when the finding has no thread and no proposal.
 */
export function ThreadMark({ finding, onOpen }: { finding: Finding; onOpen: () => void }) {
  const messages = finding.threadSize ?? 0
  const proposals = finding.proposals?.length ?? 0
  if (messages === 0 && proposals === 0) return null
  const label = `Open the thread: ${describeThread(finding)}`
  return (
    <Tooltip content={label}>
      <button
        type="button"
        className="thr-row-mark"
        aria-label={label}
        data-proposals={proposals > 0 || undefined}
        onClick={onOpen}
      >
        <Icon name="comment" size={12} />
        <span className="thr-row-count">{messages}</span>
        {proposals > 0 && <span className="thr-row-dot" aria-hidden="true" />}
      </button>
    </Tooltip>
  )
}

export interface FindingRowsProps {
  findings: readonly Finding[]
  selectedKey?: string
  onSelectFinding: (key: string) => void
  /** Opens a finding with its thread: the thread mark, or Enter on the selected row. */
  onOpenFinding: (key: string) => void
  /** Shown under the selected finding: its panel and actions. */
  renderDetail?: (finding: Finding) => ReactNode
}

/**
 * The findings grouped by severity (UX §1.1), as `FindingsList` draws them, with each row's thread mark (THR §9).
 * Enter on the selected row opens it. A local adapter until `FindingsList` takes a row slot (see the THR-6 report).
 */
export function FindingRows({
  findings,
  selectedKey,
  onSelectFinding,
  onOpenFinding,
  renderDetail,
}: FindingRowsProps) {
  const selectedRow = useRef<HTMLLIElement>(null)
  useEffect(() => {
    selectedRow.current?.scrollIntoView?.({ block: 'nearest' })
  }, [selectedKey])

  if (findings.length === 0) return null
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
                const onKeyDown = (event: KeyboardEvent) => {
                  // Enter on the selected row opens it, as a second click would close it
                  if (event.key === 'Enter' && selected && !event.metaKey && !event.ctrlKey) {
                    event.preventDefault()
                    onOpenFinding(finding.key)
                  }
                }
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
                      <ThreadMark finding={finding} onOpen={() => onOpenFinding(finding.key)} />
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
