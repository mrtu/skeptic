import { Badge, CountChips, Icon, Tooltip } from '../../ui'
import { entryKindLabel, shortSymbol } from '../code/symbols'
import { revealBidi } from '../review/markdown'
import {
  counted,
  COVERAGE_MEANING,
  coverageOf,
  fileName,
  formatRisk,
  otherNotes,
  riskTerms,
  severityCounts,
  unknownSymbolFiles,
  type Counted,
  type Finding,
  type ReviewUnit,
  type Signal,
} from './model'

/** A signal kind as words: `TENANT_SCOPE` reads "tenant scope". */
export function signalLabel(kind: string): string {
  const words = kind.toLowerCase().replace(/_/g, ' ').trim()
  return words.charAt(0).toUpperCase() + words.slice(1)
}

/** Shows lines in the diff, or the file read-only. False when there is nowhere to show them. */
export type ShowLines = (path: string, side: 'BASE' | 'HEAD', start: number, end: number) => void

/** A `File.java:42` link into the diff, the full path in its tooltip. Paths are untrusted text. */
export function LineLink({
  path,
  line,
  end,
  side = 'HEAD',
  onShow,
}: {
  path: string
  line: number
  end?: number
  side?: 'BASE' | 'HEAD'
  onShow: ShowLines
}) {
  const label = `${fileName(path)}:${line}${end !== undefined && end !== line ? `-${end}` : ''}`
  return (
    <Tooltip content={`${path}${side === 'BASE' ? ' (merge-base)' : ''}`}>
      <button
        type="button"
        className="plan-line-link"
        onClick={() => onShow(path, side, line, end ?? line)}
      >
        {revealBidi(label)}
      </button>
    </Tooltip>
  )
}

function SignalRow({ signal, onShow }: { signal: Signal; onShow: ShowLines }) {
  return (
    <li className="plan-signal">
      <span className="plan-signal-kind">{signalLabel(signal.kind)}</span>
      <Tooltip content={`Weight ${formatRisk(signal.weight)} in the risk`}>
        <span className="plan-weight" tabIndex={0}>
          {formatRisk(signal.weight)}
        </span>
      </Tooltip>
      <span className="plan-signal-message">{revealBidi(signal.message)}</span>
      {signal.path && signal.line !== undefined ? (
        <LineLink path={signal.path} line={signal.line} onShow={onShow} />
      ) : signal.path ? (
        <span className="plan-meta" title={signal.path}>
          {revealBidi(fileName(signal.path))}
        </span>
      ) : null}
    </li>
  )
}

/** Signals as a list: kind, weight, the message as text, and its place as a link into the diff. */
export function SignalList({
  signals,
  onShow,
  label,
}: {
  signals: readonly Signal[]
  onShow: ShowLines
  label: string
}) {
  return (
    <ul className="plan-signals" aria-label={label}>
      {signals.map((s, i) => (
        <SignalRow key={i} signal={s} onShow={onShow} />
      ))}
    </ul>
  )
}

function CountedValue({ value }: { value: Counted }) {
  if (!value.incomplete) return <span>{value.text}</span>
  return (
    <Tooltip content={COVERAGE_MEANING[value.incomplete]}>
      <span className="plan-incomplete" tabIndex={0} data-coverage={value.incomplete}>
        <Icon name="alert" size={12} />
        {value.text}
      </span>
    </Tooltip>
  )
}

function SymbolButton({
  id,
  kinds,
  selected,
  onSymbol,
}: {
  id: string
  kinds?: readonly string[]
  selected: boolean
  onSymbol: (symbol: string) => void
}) {
  return (
    <Tooltip content={`${id}: show in the Flow view`}>
      <button
        type="button"
        className="plan-symbol"
        aria-pressed={selected}
        onClick={() => onSymbol(id)}
      >
        <span className="plan-symbol-name">{revealBidi(shortSymbol(id))}</span>
        {kinds && kinds.length > 0 && (
          <span className="plan-change-kinds">{kinds.map((k) => k.toLowerCase()).join(', ')}</span>
        )}
      </button>
    </Tooltip>
  )
}

/** The unit's bundle in short (DESIGN §6.6): change kinds, entry points reached, tests, callers, cross-cutting. */
function BundleSummary({
  unit,
  selectedSymbol,
  onSymbol,
}: {
  unit: ReviewUnit
  selectedSymbol?: string
  onSymbol: (symbol: string) => void
}) {
  const bundle = unit.bundle
  if (!bundle) {
    return <p className="plan-meta">The plan sent no bundle for this unit.</p>
  }
  const kinds = new Map((bundle.symbols ?? []).map((s) => [s.id, s.changeKinds]))
  const entries = bundle.entryPoints ?? []
  const tests = bundle.tests ?? []
  const notes = [...otherNotes(unit), ...(bundle.cut ?? []).map((c) => `Cut to fit: ${c}`)]
  return (
    <dl className="plan-bundle" aria-label="Bundle">
      {unit.symbols.length > 0 && (
        <>
          <dt>Changed</dt>
          <dd>
            <ul className="plan-symbols">
              {unit.symbols.map((id) => (
                <li key={id}>
                  <SymbolButton
                    id={id}
                    kinds={kinds.get(id) ?? bundle.changeKinds?.[id]}
                    selected={selectedSymbol === id}
                    onSymbol={onSymbol}
                  />
                </li>
              ))}
            </ul>
          </dd>
        </>
      )}
      {unit.symbols.length > 0 && (
        <>
          <dt>Entry points</dt>
          <dd>
            <CountedValue value={counted(entries.length, coverageOf(bundle, 'entryPoints'))} />
            {entries.length > 0 && (
              <ul className="plan-list">
                {entries.map((e, i) => {
                  const kind = e.entryPoint ? entryKindLabel(e.entryPoint.kind) : 'Entry point'
                  const name = e.entryPoint?.displayName ?? shortSymbol(e.entryPoint?.symbol ?? '')
                  // Display names often start with their kind already ("GraphQL mutation saveExperiment")
                  return (
                    <li key={i}>
                      {!name.startsWith(kind) && <span className="plan-meta">{kind} </span>}
                      {revealBidi(name)}
                    </li>
                  )
                })}
              </ul>
            )}
          </dd>
          <dt>Tests</dt>
          <dd>
            <CountedValue value={counted(tests.length, coverageOf(bundle, 'tests'))} />
            {tests.length > 0 && (
              <ul className="plan-list">
                {tests.map((t) => (
                  <li key={t}>{revealBidi(t)}</li>
                ))}
              </ul>
            )}
          </dd>
          <dt>Callers</dt>
          <dd>
            <CountedValue
              value={counted((bundle.callers ?? []).length, coverageOf(bundle, 'callers'))}
            />
          </dd>
        </>
      )}
      {(bundle.crossCutting ?? []).length > 0 && (
        <>
          <dt>Cross-cutting</dt>
          <dd>
            <ul className="plan-list">
              {bundle.crossCutting!.map((c, i) => (
                <li key={i}>
                  {revealBidi(
                    c.summary ??
                      `${shortSymbol(c.crossCutting ?? '')} wraps ${c.wraps ?? 'many'} entry points`,
                  )}
                </li>
              ))}
            </ul>
          </dd>
        </>
      )}
      <dt>Risk</dt>
      <dd className="plan-meta">{riskTerms(unit)}</dd>
      {notes.length > 0 && (
        <>
          <dt>Notes</dt>
          <dd>
            <ul className="plan-list">
              {notes.map((n, i) => (
                <li key={i}>{revealBidi(n)}</li>
              ))}
            </ul>
          </dd>
        </>
      )}
    </dl>
  )
}

/** The unit's symbols in short, then its files, on one line: the full lists in the tooltip. */
function UnitWhere({ unit }: { unit: ReviewUnit }) {
  const symbols = unit.symbols.map(shortSymbol)
  const files = [...new Set(unit.paths.map(fileName))]
  const text = [symbols.join(', '), files.join(', ')].filter(Boolean).join(' · ')
  if (!text) return null
  const full = [...unit.symbols, ...unit.paths].join('\n')
  return (
    <Tooltip content={full}>
      <p className="plan-unit-where" tabIndex={0}>
        {revealBidi(text)}
      </p>
    </Tooltip>
  )
}

export interface UnitItemProps {
  unit: ReviewUnit
  findings: readonly Finding[]
  expanded: boolean
  selected: boolean
  selectedSymbol?: string
  onToggle: () => void
  onSymbol: (symbol: string) => void
  onShow: ShowLines
}

/**
 * One review unit: position, title, finding badges and risk, its signal chips, and, expanded, its signals and its
 * bundle in short. Titles, symbols, paths and messages are untrusted text.
 */
export function UnitItem({
  unit,
  findings,
  expanded,
  selected,
  selectedSymbol,
  onToggle,
  onSymbol,
  onShow,
}: UnitItemProps) {
  const counts = severityCounts(findings)
  const unknown = unknownSymbolFiles(unit)
  const kinds = [...new Set(unit.signals.map((s) => s.kind))]
  const body = `plan-unit-${unit.id}`
  return (
    <li className="plan-unit" data-selected={selected || undefined} data-unit={unit.id}>
      <div className="plan-unit-head">
        <Tooltip content={unit.title}>
          <button
            type="button"
            className="plan-unit-toggle"
            aria-expanded={expanded}
            aria-controls={body}
            onClick={onToggle}
          >
            <Icon name={expanded ? 'chevron-down' : 'chevron-right'} size={12} />
            <span className="plan-unit-pos">{unit.position}</span>
            <span className="plan-unit-title">{revealBidi(unit.title)}</span>
          </button>
        </Tooltip>
        {findings.length > 0 && <CountChips counts={counts} />}
        <Tooltip content={riskTerms(unit)}>
          <span className="plan-risk" tabIndex={0} aria-label={`Risk ${formatRisk(unit.risk)}`}>
            {formatRisk(unit.risk)}
          </span>
        </Tooltip>
      </div>
      <UnitWhere unit={unit} />
      {(kinds.length > 0 || unknown.length > 0) && (
        <div className="plan-unit-chips">
          {unknown.length > 0 && (
            <Badge
              tone="attention"
              glyph="alert"
              tooltip="The index was not ready when the plan was made, so the plan does not know this unit's symbols"
            >
              Symbols unavailable
            </Badge>
          )}
          {kinds.map((k) => {
            const n = unit.signals.filter((s) => s.kind === k).length
            return (
              <span key={k} className="plan-chip">
                {signalLabel(k)}
                {n > 1 ? ` ×${n}` : ''}
              </span>
            )
          })}
        </div>
      )}
      {expanded && (
        <div className="plan-unit-body" id={body}>
          {unknown.length > 0 && (
            <p className="plan-unavailable" role="note">
              <Icon name="alert" size={12} />
              <span>
                Symbols unavailable: an index side was not ready when the plan was made, so callers,
                entry points and tests were not traced for{' '}
                {unknown.map((p, i) => (
                  <span key={p} title={p}>
                    {i > 0 ? ', ' : ''}
                    {revealBidi(fileName(p))}
                  </span>
                ))}
                .
              </span>
            </p>
          )}
          {unit.signals.length > 0 && (
            <SignalList
              signals={unit.signals}
              onShow={onShow}
              label={`Signals of unit ${unit.position}`}
            />
          )}
          <BundleSummary unit={unit} selectedSymbol={selectedSymbol} onSymbol={onSymbol} />
        </div>
      )}
    </li>
  )
}
