import type { components } from '../../../api/schema'

type Finding = components['schemas']['Finding']
type Severity = components['schemas']['Severity']

interface FindingsListProps {
  findings: Finding[]
  selectedKey?: string
  onSelectFinding: (key: string) => void
}

const severityOrder: Severity[] = ['BLOCKER', 'WARNING', 'SUGGESTION', 'NIT']

const severityColors = {
  BLOCKER: '#d73a49',
  WARNING: '#e36209',
  SUGGESTION: '#0366d6',
  NIT: '#6a737d',
}

export function FindingsList({ findings, selectedKey, onSelectFinding }: FindingsListProps) {
  // Group findings by severity
  const findingsBySeverity = severityOrder.reduce(
    (acc, severity) => {
      acc[severity] = findings.filter((f) => f.severity === severity)
      return acc
    },
    {} as Record<Severity, Finding[]>,
  )

  return (
    <div className="findings-list">
      <h2>Findings</h2>
      {severityOrder.map((severity) => {
        const severityFindings = findingsBySeverity[severity]
        if (severityFindings.length === 0) return null

        return (
          <div key={severity} className="severity-group">
            <h3 style={{ color: severityColors[severity] }}>
              {severity} ({severityFindings.length})
            </h3>
            <ul>
              {severityFindings.map((finding) => (
                <li
                  key={finding.key}
                  className={selectedKey === finding.key ? 'selected' : ''}
                  onClick={() => onSelectFinding(finding.key)}
                  style={{ cursor: 'pointer' }}
                >
                  <div className="finding-item">
                    <div className="finding-header">
                      <strong>{finding.title}</strong>
                      <span className="finding-status">{finding.status}</span>
                    </div>
                    <div className="finding-meta">
                      {finding.fileId && <span className="file-id">{finding.fileId}</span>}
                      <span className="origin">{finding.origin}</span>
                    </div>
                  </div>
                </li>
              ))}
            </ul>
          </div>
        )
      })}
      {findings.length === 0 && <p>No findings</p>}
    </div>
  )
}
