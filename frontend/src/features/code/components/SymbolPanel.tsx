import { useEffect, useRef, useState, type ReactNode } from 'react'
import {
  useCallees,
  useCallers,
  useDefinition,
  useEntryPaths,
  useOverrides,
  useReferences,
} from '../api'
import { fileName } from '../location'
import { NO_SYMBOL_TEXT } from '../providers'
import { entryKindLabel, shortSymbol } from '../symbols'
import type { CodePosition, CodeSymbol, EntryPath, EntryPaths } from '../types'
import { CallHierarchy } from './CallHierarchy'
import {
  CallSiteList,
  CodeErrorNotice,
  CUT_REASON,
  EmptyReasons,
  type Navigate,
} from './CallSiteList'
import { IndexNotice, notReady } from './IndexNotice'

export type PanelSection =
  | 'symbol'
  | 'callers'
  | 'callees'
  | 'hierarchy'
  | 'overrides'
  | 'tests'
  | 'entryPaths'
  | 'references'

/** A request to show a section, again even when it is the same one: `nonce` tells repeats apart. */
export interface PanelFocus {
  section: PanelSection
  nonce: number
}

export interface SymbolPanelProps {
  /** The position whose symbol the panel shows. */
  target?: CodePosition
  focus?: PanelFocus
  onNavigate: Navigate
}

const OPEN_FIRST: Record<PanelSection, boolean> = {
  symbol: true,
  callers: true,
  callees: true,
  overrides: true,
  tests: true,
  hierarchy: false,
  entryPaths: false,
  references: false,
}

function Section({
  id,
  title,
  open,
  onToggle,
  children,
  sectionRef,
}: {
  id: PanelSection
  title: string
  open: boolean
  onToggle: (open: boolean) => void
  children: ReactNode
  sectionRef: (node: HTMLDetailsElement | null) => void
}) {
  return (
    <details
      className={`code-panel-section code-panel-${id}`}
      open={open}
      ref={sectionRef}
      onToggle={(e) => {
        const now = (e.currentTarget as HTMLDetailsElement).open
        if (now !== open) onToggle(now)
      }}
    >
      <summary>{title}</summary>
      {open && <div className="code-panel-body">{children}</div>}
    </details>
  )
}

/** The symbol's header: signature as code, Javadoc and overlay notes as text, never as HTML (DESIGN §11.4). */
function SymbolCard({
  symbol,
  sha,
  onNavigate,
}: {
  symbol: CodeSymbol
  sha: string
  onNavigate: Navigate
}) {
  return (
    <div className="code-symbol">
      <p className="code-symbol-kind">{symbol.kind.toLowerCase().replace('_', ' ')}</p>
      <h2 className="code-symbol-name" title={symbol.id}>
        {shortSymbol(symbol.id)}
      </h2>
      <pre className="code-signature">
        <code>{symbol.signature}</code>
      </pre>
      {symbol.annotations && symbol.annotations.length > 0 && (
        <p className="code-annotations">{symbol.annotations.join(' ')}</p>
      )}
      {symbol.entryPoint && (
        <p>
          <span className="code-entry-badge">{symbol.entryPoint.displayName}</span>
          {symbol.entryPoint.crossCutting && (
            <span className="code-note-inline">cross-cutting</span>
          )}
        </p>
      )}
      {symbol.javadoc ? (
        <div className="code-javadoc">{symbol.javadoc}</div>
      ) : (
        <p className="code-note">No Javadoc.</p>
      )}
      <button
        type="button"
        className="code-site-link"
        onClick={() =>
          onNavigate({
            sha,
            path: symbol.path,
            line: symbol.namePosition?.line ?? symbol.lines.start,
            column: symbol.namePosition?.column,
            label: shortSymbol(symbol.id),
          })
        }
      >
        Declared in {fileName(symbol.path)}:{symbol.lines.start}
      </button>
      {symbol.overlay && symbol.overlay.length > 0 && (
        <ul className="code-overlay-notes" aria-label="Overlay notes">
          {symbol.overlay.map((note, i) => (
            <li key={i} className={note.stale ? 'code-overlay-stale' : undefined}>
              <span className="code-overlay-kind">
                {note.module} · {note.kind}
                {note.stale ? ' · stale' : ''}
              </span>
              <span className="code-overlay-text">{note.text}</span>
            </li>
          ))}
        </ul>
      )}
    </div>
  )
}

function OverridesList({
  sha,
  symbol,
  onNavigate,
}: {
  sha: string
  symbol: string
  onNavigate: Navigate
}) {
  const overrides = useOverrides(sha, symbol)
  if (overrides.isPending) return <p className="code-loading">Loading overrides...</p>
  if (overrides.isError) {
    return (
      <CodeErrorNotice
        error={overrides.error}
        what="overrides"
        retry={() => void overrides.refetch()}
      />
    )
  }
  const { data } = overrides
  if (notReady(data.index)) return <IndexNotice index={data.index} />
  return (
    <>
      {data.overrides.length === 0 ? (
        <p className="code-empty">No overrides: it overrides nothing and nothing overrides it.</p>
      ) : (
        <ul className="code-site-list">
          {data.overrides.map((s) => (
            <li key={s.id} className="code-site" data-symbol={s.id}>
              <button
                type="button"
                className="code-site-link"
                title={s.id}
                onClick={() =>
                  onNavigate({
                    sha,
                    path: s.path,
                    line: s.namePosition?.line ?? s.lines.start,
                    label: shortSymbol(s.id),
                  })
                }
              >
                <span className="code-site-name">{shortSymbol(s.id)}</span>
                <span className="code-site-where">
                  {fileName(s.path)}:{s.lines.start}
                </span>
              </button>
            </li>
          ))}
        </ul>
      )}
      {data.truncated && (
        <p className="code-truncated">More overrides may exist than are listed: {CUT_REASON}.</p>
      )}
    </>
  )
}

function PathSteps({
  sha,
  path,
  onNavigate,
}: {
  sha: string
  path: EntryPath
  onNavigate: Navigate
}) {
  return (
    <ol className="code-entry-steps">
      {path.steps.map((step, i) => (
        <li
          key={i}
          className={`code-confidence-${step.confidence.toLowerCase()}`}
          data-symbol={step.caller}
        >
          <button
            type="button"
            className="code-site-link"
            title={`${step.caller}\n${step.path}:${step.line}`}
            onClick={() =>
              onNavigate({ sha, path: step.path, line: step.line, label: shortSymbol(step.caller) })
            }
          >
            {shortSymbol(step.caller)}
          </button>
          {step.via && <span className="code-via">via {shortSymbol(step.via)}</span>}
          {step.confidence === 'NAME' && <span className="code-name-match">name match</span>}
        </li>
      ))}
    </ol>
  )
}

/**
 * What the entry point search covers at this commit (FIX-20): the kinds the index recorded, where the tests came
 * from, and the app's notes on what is left out. The notes are the app's text, shown as text.
 */
function Coverage({ result, tests }: { result: EntryPaths; tests: boolean }) {
  const kinds = result.entryPointKinds ?? []
  const notes = result.coverageNotes ?? []
  return (
    <>
      {!tests && result.entryPointKinds && (
        <p className="code-note">
          {kinds.length === 0
            ? 'The index recorded no entry points at this commit.'
            : `Entry point kinds the index recorded: ${kinds.map(entryKindLabel).join(', ')}`}
        </p>
      )}
      {tests && result.testsFrom === 'TEST_ANNOTATIONS' && (
        <p className="code-note">
          Tests here are methods with a JUnit test annotation: the index records no test entry
          points at this commit.
        </p>
      )}
      {notes.length > 0 && (
        <ul className="code-coverage-notes" aria-label="What the search covers">
          {notes.map((note, i) => (
            <li key={i}>{note}</li>
          ))}
        </ul>
      )}
    </>
  )
}

/** Entry points that reach the symbol, tests apart: the "Trace to entry points" view and the tests list. */
function EntryPathList({
  sha,
  result,
  tests,
  onNavigate,
}: {
  sha: string
  result: EntryPaths
  tests: boolean
  onNavigate: Navigate
}) {
  if (notReady(result.index)) return <IndexNotice index={result.index} />
  const paths = result.paths.filter((p) => (p.entryPoint.kind === 'TEST') === tests)
  return (
    <>
      <Coverage result={result} tests={tests} />
      {paths.length === 0 ? (
        tests ? (
          <>
            <p className="code-empty">No test reaches this symbol through the call graph.</p>
            <p className="code-note">
              Tests that reach it through reflection, wiring or unresolved calls are not seen.
            </p>
          </>
        ) : (
          <>
            <p className="code-empty">No entry point reaches this symbol through the call graph.</p>
            {/* The app ends the reasons with the coverage notes shown above: each once (N21-3) */}
            <EmptyReasons
              reasons={result.emptyReasons?.filter(
                (reason) => !(result.coverageNotes ?? []).includes(reason),
              )}
            />
          </>
        )
      ) : (
        <ul className="code-entry-paths">
          {paths.map((p, i) => (
            <li key={`${p.entryPoint.symbol}:${i}`} data-symbol={p.entryPoint.symbol}>
              <span className="code-entry-badge">{p.entryPoint.displayName}</span>
              {p.entryPoint.crossCutting && <span className="code-note-inline">cross-cutting</span>}
              <PathSteps sha={sha} path={p} onNavigate={onNavigate} />
            </li>
          ))}
        </ul>
      )}
      {result.truncated && (
        <p className="code-truncated">
          More entry points may reach this symbol than are listed: {CUT_REASON}.
        </p>
      )}
    </>
  )
}

function ReferenceList({ target, onNavigate }: { target: CodePosition; onNavigate: Navigate }) {
  const references = useReferences(target)
  if (references.isPending) return <p className="code-loading">Loading references...</p>
  if (references.isError) {
    return (
      <CodeErrorNotice
        error={references.error}
        what="references"
        retry={() => void references.refetch()}
      />
    )
  }
  const { data } = references
  if (notReady(data.index)) return <IndexNotice index={data.index} />
  // A position on no name (a local, a keyword) names no symbol: that is not "no references" (FIX-20)
  if (!data.symbol) return <p className="code-empty">{NO_SYMBOL_TEXT}</p>
  return (
    <>
      {data.references.length === 0 ? (
        <p className="code-empty">No references found in the indexed sources.</p>
      ) : (
        <ul className="code-site-list">
          {data.references.map((r, i) => (
            <li
              key={`${r.path}:${r.line}:${r.column}:${i}`}
              className={`code-site code-confidence-${r.confidence.toLowerCase()}`}
            >
              <button
                type="button"
                className="code-site-link"
                title={`${r.from}\n${r.path}:${r.line}`}
                onClick={() =>
                  onNavigate({
                    sha: target.sha,
                    path: r.path,
                    line: r.line,
                    column: r.column,
                    label: shortSymbol(r.from),
                  })
                }
              >
                <span className="code-site-name">{shortSymbol(r.from)}</span>
                <span className="code-site-where">
                  {fileName(r.path)}:{r.line}
                </span>
              </button>
              <span className="code-depth">{r.kind.toLowerCase().replace('_', ' ')}</span>
            </li>
          ))}
        </ul>
      )}
      {data.truncated && (
        <p className="code-truncated">More references may exist than are listed: {CUT_REASON}.</p>
      )}
    </>
  )
}

/**
 * The Symbol panel (DESIGN §11.2): signature, Javadoc and overlay notes, callers, callees, overrides, tests,
 * entry points, the call hierarchy and references of the symbol at a position. Every text from the API is
 * rendered as text.
 */
export function SymbolPanel({ target, focus, onNavigate }: SymbolPanelProps) {
  const [open, setOpen] = useState(OPEN_FIRST)
  const sections = useRef(new Map<PanelSection, HTMLDetailsElement>())
  const definition = useDefinition(target)
  const symbol = definition.data?.symbol
  const sha = target?.sha ?? ''
  const id = symbol?.id
  const callers = useCallers(sha, id, open.callers)
  const callees = useCallees(sha, id, open.callees)
  const entryPaths = useEntryPaths(sha, open.tests || open.entryPaths ? id : undefined)

  useEffect(() => {
    if (!focus) return
    setOpen((now) => ({ ...now, [focus.section]: true }))
    // After the section has opened
    const frame = requestAnimationFrame(() =>
      sections.current.get(focus.section)?.scrollIntoView?.({ block: 'nearest' }),
    )
    return () => cancelAnimationFrame(frame)
  }, [focus])

  const section = (key: PanelSection, title: string, children: ReactNode) => (
    <Section
      id={key}
      title={title}
      open={open[key]}
      onToggle={(now) => setOpen((was) => ({ ...was, [key]: now }))}
      sectionRef={(node) => {
        if (node) sections.current.set(key, node)
        else sections.current.delete(key)
      }}
    >
      {children}
    </Section>
  )

  let body: ReactNode
  if (!target) {
    body = <p className="code-empty">Click a name in the code to see its symbol here.</p>
  } else if (definition.isPending) {
    body = <p className="code-loading">Looking up the symbol...</p>
  } else if (definition.isError) {
    body = (
      <CodeErrorNotice
        error={definition.error}
        what="symbol here"
        retry={() => void definition.refetch()}
      />
    )
  } else if (notReady(definition.data.index)) {
    body = <IndexNotice index={definition.data.index} />
  } else if (!symbol) {
    body = (
      <>
        <IndexNotice index={definition.data.index} />
        <p className="code-empty">{NO_SYMBOL_TEXT}</p>
      </>
    )
  } else {
    const pending = (what: string) => <p className="code-loading">Loading {what}...</p>
    body = (
      <>
        <IndexNotice index={definition.data.index} />
        {section(
          'symbol',
          'Signature and docs',
          <SymbolCard symbol={symbol} sha={sha} onNavigate={onNavigate} />,
        )}
        {section(
          'callers',
          'Callers',
          callers.isPending ? (
            pending('callers')
          ) : callers.isError ? (
            <CodeErrorNotice
              error={callers.error}
              what="callers"
              retry={() => void callers.refetch()}
            />
          ) : (
            <CallSiteList
              sha={sha}
              result={callers.data}
              direction="callers"
              onNavigate={onNavigate}
            />
          ),
        )}
        {section(
          'callees',
          'Callees',
          callees.isPending ? (
            pending('callees')
          ) : callees.isError ? (
            <CodeErrorNotice
              error={callees.error}
              what="callees"
              retry={() => void callees.refetch()}
            />
          ) : (
            <CallSiteList
              sha={sha}
              result={callees.data}
              direction="callees"
              onNavigate={onNavigate}
            />
          ),
        )}
        {section(
          'overrides',
          'Overrides',
          <OverridesList sha={sha} symbol={symbol.id} onNavigate={onNavigate} />,
        )}
        {section(
          'tests',
          'Tests',
          entryPaths.isPending ? (
            pending('tests')
          ) : entryPaths.isError ? (
            <CodeErrorNotice
              error={entryPaths.error}
              what="tests"
              retry={() => void entryPaths.refetch()}
            />
          ) : (
            <EntryPathList sha={sha} result={entryPaths.data} tests onNavigate={onNavigate} />
          ),
        )}
        {section(
          'entryPaths',
          'Entry points',
          entryPaths.isPending ? (
            pending('entry points')
          ) : entryPaths.isError ? (
            <CodeErrorNotice
              error={entryPaths.error}
              what="entry points"
              retry={() => void entryPaths.refetch()}
            />
          ) : (
            <EntryPathList
              sha={sha}
              result={entryPaths.data}
              tests={false}
              onNavigate={onNavigate}
            />
          ),
        )}
        {section(
          'hierarchy',
          'Call hierarchy',
          <CallHierarchy
            key={symbol.id}
            root={{ sha, symbol: symbol.id, path: symbol.path, line: symbol.lines.start }}
            onNavigate={onNavigate}
          />,
        )}
        {section(
          'references',
          'References',
          <ReferenceList target={target} onNavigate={onNavigate} />,
        )}
      </>
    )
  }

  return (
    <aside className="code-panel" aria-label="Symbol">
      {body}
    </aside>
  )
}
