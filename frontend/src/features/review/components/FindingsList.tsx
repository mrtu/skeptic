import type { components } from '../../../api/schema'

type Finding = components['schemas']['Finding']
type Severity = components['schemas']['Severity']

interface FindingsListProps {
  findings: Finding[]
  selectedKey?: string
  onSelectFinding: (key: string) => void
}

/** A finding's status and origin in words, kept apart from its id (first look at the app, 2026-12-10). */
const STATUS: Record<Finding['status'], string> = {
  DRAFT: 'draft',
  OPEN: 'open',
  FIXED: 'fixed',
  NOT_RELEVANT: 'not relevant',
  VOIDED: 'voided',
  REGRESSED: 'regressed',
}

const ORIGIN: Record<Finding['origin'], string> = {
  FILE: 'from the review file',
  SUBMISSION: 'submitted by the agent',
  HUMAN: 'added by hand',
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
                    </div>
                    <div className="finding-meta">
                      {[finding.fileId, STATUS[finding.status], ORIGIN[finding.origin]]
                        .filter((part) => part !== undefined)
                        .join(' · ')}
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
