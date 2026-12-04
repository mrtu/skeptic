import { SafeMarkdown } from '../markdown'
import type { components } from '../../../api/schema'

type Finding = components['schemas']['Finding']

interface FindingPanelProps {
  finding: Finding
}

export function FindingPanel({ finding }: FindingPanelProps) {
  return (
    <div className="finding-panel">
      <div className="finding-header">
        <h2>{finding.title}</h2>
        <div className="finding-badges">
          <span className={`severity severity-${finding.severity.toLowerCase()}`}>
            {finding.severity}
          </span>
          <span className={`status status-${finding.status.toLowerCase()}`}>{finding.status}</span>
        </div>
      </div>

      {finding.body && (
        <div className="finding-body">
          <SafeMarkdown>{finding.body}</SafeMarkdown>
        </div>
      )}

      <div className="finding-metadata">
        <div className="meta-row">
          <strong>Origin:</strong> {finding.origin}
        </div>
        <div className="meta-row">
          <strong>Introduced:</strong> {finding.introduced}
        </div>
        {finding.fileId && (
          <div className="meta-row">
            <strong>File ID:</strong> {finding.fileId}
          </div>
        )}
      </div>

      {finding.anchors.length > 0 && (
        <div className="finding-anchors">
          <h3>Where</h3>
          {finding.anchors.map((anchor, index) => (
            <div key={index} className="anchor">
              <code>
                {anchor.path}:{anchor.lines.start}
                {anchor.lines.end !== anchor.lines.start && `-${anchor.lines.end}`}
              </code>
              <span className="anchor-meta">
                {anchor.role} · {anchor.side}
                {anchor.drifted && ' · DRIFTED'}
              </span>
            </div>
          ))}
        </div>
      )}

      {finding.flow.length > 0 && (
        <div className="finding-flow">
          <h3>Flow</h3>
          <ol>
            {finding.flow.map((step, index) => (
              <li key={index} className="flow-step">
                <div className="step-note">{step.note}</div>
                {step.path && (
                  <div className="step-location">
                    <code>
                      {step.path}
                      {step.line && `:${step.line}`}
                    </code>
                  </div>
                )}
                {step.symbol && (
                  <div className="step-symbol">
                    <code>{step.symbol}</code>
                  </div>
                )}
                {step.computed && <span className="computed-badge">computed</span>}
              </li>
            ))}
          </ol>
        </div>
      )}
    </div>
  )
}
