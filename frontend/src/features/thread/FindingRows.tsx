import type { ReactNode } from 'react'
import { Icon, Tooltip } from '../../ui'
import { FindingsList } from '../findings'
import type { Finding } from './api'
import './thread.css'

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
 * The findings list (UX §1.1) with each row's thread mark (THR §9) in its row slot. Enter on the selected row opens
 * it.
 */
export function FindingRows({ onOpenFinding, ...props }: FindingRowsProps) {
  return (
    <FindingsList
      {...props}
      onOpenFinding={onOpenFinding}
      renderRowEnd={(finding) => (
        <ThreadMark finding={finding} onOpen={() => onOpenFinding(finding.key)} />
      )}
    />
  )
}
