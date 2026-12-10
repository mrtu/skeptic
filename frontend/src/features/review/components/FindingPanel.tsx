import { Badge, Icon, OriginMark, SeverityBadge } from '../../../ui'
import type { components } from '../../../api/schema'
import { revealBidi, SafeMarkdown } from '../markdown'
import { ORIGIN, STATUS } from './FindingsList'

type Finding = components['schemas']['Finding']
type Anchor = components['schemas']['Anchor']

interface FindingPanelProps {
  finding: Finding
  /** The title as a heading: off where the row above already shows it. */
  showTitle?: boolean
  /** Makes each anchor a button that shows its lines. */
  onAnchor?: (anchor: Anchor, index: number) => void
}

function lines(anchor: Anchor): string {
  const { start, end } = anchor.lines
  return start === end ? `${start}` : `${start}-${end}`
}

/** One finding: its body, where it is, and the flow. Every string in it is untrusted. */
export function FindingPanel({ finding, showTitle = true, onAnchor }: FindingPanelProps) {
  const edited = finding.pendingEdits.length > 0
  return (
    <div className="finding-panel">
      {showTitle && (
        <div className="finding-header">
          <h2>{revealBidi(finding.title)}</h2>
        </div>
      )}
      <div className="finding-badges">
        <SeverityBadge severity={finding.severity} />
        <Badge className={`status status-${finding.status.toLowerCase()}`}>
          {STATUS[finding.status]}
        </Badge>
        {finding.fileId && <span className="finding-file-id">{revealBidi(finding.fileId)}</span>}
        <span className="finding-origin">
          <OriginMark origin={finding.origin} edited={edited} size={14} />
          {ORIGIN[finding.origin]}
          {edited ? ', edited by you' : ''}
        </span>
        {finding.introduced && (
          <span className="finding-introduced">
            {finding.introduced === 'INTRODUCED' ? 'introduced by this PR' : 'pre-existing'}
          </span>
        )}
      </div>

      {finding.body && (
        <div className="finding-body">
          <SafeMarkdown>{finding.body}</SafeMarkdown>
        </div>
      )}

      {finding.anchors.length > 0 && (
        <div className="finding-anchors">
          <h3>Where</h3>
          <ul>
            {finding.anchors.map((anchor, index) => {
              const where = (
                <>
                  <code>
                    {revealBidi(anchor.path)}:{lines(anchor)}
                  </code>
                  <span className="anchor-meta">
                    {anchor.role === 'PRIMARY' ? 'primary' : 'related'} ·{' '}
                    {anchor.side === 'HEAD' ? 'head' : 'base'}
                    {anchor.drifted && ' · drifted'}
                  </span>
                </>
              )
              return (
                <li key={index} className="anchor">
                  {onAnchor ? (
                    <button
                      type="button"
                      className="anchor-button"
                      onClick={() => onAnchor(anchor, index)}
                    >
                      <Icon name="arrow-right" size={12} />
                      {where}
                    </button>
                  ) : (
                    where
                  )}
                </li>
              )
            })}
          </ul>
        </div>
      )}

      {finding.flow.length > 0 && (
        <div className="finding-flow">
          <h3>Flow</h3>
          <ol>
            {finding.flow.map((step, index) => (
              <li key={index} className="flow-step">
                <div className="step-note">{revealBidi(step.note)}</div>
                {step.path && (
                  <div className="step-location">
                    <code>
                      {revealBidi(step.path)}
                      {step.line && `:${step.line}`}
                    </code>
                  </div>
                )}
                {step.symbol && (
                  <div className="step-symbol">
                    <code>{revealBidi(step.symbol)}</code>
                  </div>
                )}
                {step.computed && <Badge className="computed-badge">computed</Badge>}
              </li>
            ))}
          </ol>
        </div>
      )}
    </div>
  )
}
