import { Badge, OriginMark, SeverityBadge } from '../../../ui'
import type { components } from '../../../api/schema'
import { anchorRef, buildCodeRef, CodeRefLink, type CodeRef } from '../../refs'
import { revealInvisible, SafeMarkdown } from '../markdown'
import { ORIGIN, STATUS } from './labels'

type Finding = components['schemas']['Finding']
type FlowStep = components['schemas']['FlowStep']

interface FindingPanelProps {
  finding: Finding
  /** The title as a heading: off where the row above already shows it. */
  showTitle?: boolean
}

/** The diff zone of a finding's anchor, which a click on the anchor lands on. */
export function anchorZone(key: string, index: number): string {
  return `finding:${key}:${index}`
}

/**
 * The head a finding was reviewed at, which its flow steps are about (§3.5): the commit of its first head-side
 * anchor. Undefined when it has none, and then its steps are text.
 */
export function reviewHead(finding: Finding): string | undefined {
  return finding.anchors.find((a) => a.side === 'HEAD')?.commit
}

/**
 * A flow step's ref (§3.5): its path and line at the finding's review head, or its symbol alone. A step with a
 * path is about those lines even when it names a symbol too.
 */
export function stepRef(step: FlowStep, head: string | undefined): CodeRef | undefined {
  if (!head) return undefined
  if (step.path) {
    return buildCodeRef({
      commit: head,
      side: 'HEAD',
      path: step.path,
      ...(step.line ? { lines: { start: step.line, end: step.line } } : {}),
    })
  }
  return step.symbol ? buildCodeRef({ commit: head, side: 'HEAD', symbol: step.symbol }) : undefined
}

/**
 * One finding: its body, where it is, and the flow. Every string in it is untrusted. Its anchors and flow steps are
 * code references: each opens its code the same way (REF-2), the diff for a changed file, the centre pane for an
 * unchanged one, the declaration for a symbol.
 */
export function FindingPanel({ finding, showTitle = true }: FindingPanelProps) {
  const head = reviewHead(finding)
  const edited = finding.pendingEdits.length > 0
  return (
    <div className="finding-panel">
      {showTitle && (
        <div className="finding-header">
          <h2>{revealInvisible(finding.title)}</h2>
        </div>
      )}
      <div className="finding-badges">
        <SeverityBadge severity={finding.severity} />
        <Badge className={`status status-${finding.status.toLowerCase()}`}>
          {STATUS[finding.status]}
        </Badge>
        {finding.fileId && (
          <span className="finding-file-id">{revealInvisible(finding.fileId)}</span>
        )}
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
            {finding.anchors.map((anchor, index) => (
              <li key={index} className="anchor">
                <CodeRefLink
                  codeRef={anchorRef(anchor)}
                  full
                  zone={anchorZone(finding.key, index)}
                  what={anchor.role === 'PRIMARY' ? 'Primary anchor' : 'Related anchor'}
                />
                <span className="anchor-meta">
                  {anchor.role === 'PRIMARY' ? 'primary' : 'related'} ·{' '}
                  {anchor.side === 'HEAD' ? 'head' : 'base'}
                  {anchor.drifted && ' · drifted'}
                </span>
              </li>
            ))}
          </ul>
        </div>
      )}

      {finding.flow.length > 0 && (
        <div className="finding-flow">
          <h3>Flow</h3>
          <ol>
            {finding.flow.map((step, index) => {
              const ref = stepRef(step, head)
              return (
                <li key={index} className="flow-step">
                  <div className="step-note">{revealInvisible(step.note)}</div>
                  {(step.path || step.symbol) && (
                    <div className={step.path ? 'step-location' : 'step-symbol'}>
                      <CodeRefLink codeRef={ref} full what={`Flow step ${index + 1}`}>
                        {ref ? undefined : (
                          <code>
                            {revealInvisible(
                              step.path
                                ? `${step.path}${step.line ? `:${step.line}` : ''}`
                                : step.symbol!,
                            )}
                          </code>
                        )}
                      </CodeRefLink>
                    </div>
                  )}
                  {step.path && step.symbol && (
                    <div className="step-symbol">
                      <code>{revealInvisible(step.symbol)}</code>
                    </div>
                  )}
                  {step.computed && <Badge className="computed-badge">computed</Badge>}
                </li>
              )
            })}
          </ol>
        </div>
      )}
    </div>
  )
}
