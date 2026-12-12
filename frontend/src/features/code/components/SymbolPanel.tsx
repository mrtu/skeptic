import { useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import {
  AddNote,
  kindSpec,
  useFileAnnotations,
  useNoteScope,
  type Annotation,
} from '../../annotations'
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
import { Answer, CallSiteList, CodeErrorNotice, CUT_REASON, EmptyReasons } from './CallSiteList'
import { CodeRefLink, useRefAt } from '../../refs'
import { revealInvisible } from '../../review/markdown'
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
  /** The PR's notes on the method and its calls, and "Add a note" (REF-5). */
  | 'note'

/** A request to show a section, again even when it is the same one: `nonce` tells repeats apart. */
export interface PanelFocus {
  section: PanelSection
  nonce: number
}

export interface SymbolPanelProps {
  /** The position whose symbol the panel shows. */
  target?: CodePosition
  focus?: PanelFocus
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
  note: true,
}

const NOTE_KINDS_SHOWN = new Set(['graph-note', 'stage-note'])

/**
 * The PR's graph and stage notes on a method and on the calls it makes (REF-5), as rows with their links, from the
 * page of the method's file. Then "Add a note" on the method: the context menu's "Add a note" opens it at once, and
 * each call in Callees and Callers takes its own.
 */
function NotesSection({
  pr,
  sha,
  symbol,
  adding,
}: {
  pr: number
  sha: string
  symbol: CodeSymbol
  /** Changes on each "Add a note" from the menu: the form opens again. */
  adding: number | undefined
}) {
  const file = useFileAnnotations(pr, symbol.path)
  const rows = useMemo(() => {
    const out: { annotation: Annotation; target: number; call: boolean }[] = []
    for (const a of file.page?.items ?? []) {
      if (!NOTE_KINDS_SHOWN.has(a.kind)) continue
      a.targets.forEach((t, target) => {
        const at = t.resolved.at ?? t.ref
        if ((at.symbol ?? t.ref.symbol) !== symbol.id) return
        out.push({ annotation: a, target, call: (at.callee ?? t.ref.callee) !== undefined })
      })
    }
    return out
  }, [file.page, symbol.id])
  const method = rows.filter((r) => !r.call)
  const calls = rows.filter((r) => r.call)
  const list = (items: typeof rows, label: string) =>
    items.length > 0 && (
      <ul className="ann-rows code-notes" aria-label={label}>
        {items.map(({ annotation, target }) => {
          const spec = kindSpec(annotation.kind)
          const Row = spec.renderers.Row
          return (
            <Row
              key={`${annotation.id}:${target}`}
              annotation={annotation}
              spec={spec}
              target={target}
            />
          )
        })}
      </ul>
    )
  return (
    <div className="code-notes-section">
      {file.isError && (
        <p className="code-note" role="status">
          The notes of PR #{pr} could not be loaded.
        </p>
      )}
      {file.page && rows.length === 0 && <p className="code-empty">No notes on this method yet.</p>}
      {list(method, 'Notes on the method')}
      {list(calls, 'Notes on the calls it makes')}
      <AddNote
        key={adding ?? 'idle'}
        sha={sha}
        pr={pr}
        target={{ symbol: symbol.id }}
        open={adding !== undefined}
      />
    </div>
  )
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
/** A declaration's ref: the symbol at its name's line, which opens where its name is. */
function declarationRef(
  refAt: ReturnType<typeof useRefAt>,
  sha: string,
  id: string,
  path: string,
  line: number,
) {
  return refAt(sha, { path, lines: { start: line, end: line }, symbol: id })
}

function SymbolCard({ symbol, sha }: { symbol: CodeSymbol; sha: string }) {
  const refAt = useRefAt()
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
      <CodeRefLink
        codeRef={declarationRef(
          refAt,
          sha,
          symbol.id,
          symbol.path,
          symbol.namePosition?.line ?? symbol.lines.start,
        )}
        className="code-site-link"
        what="Declaration"
      >
        Declared in {fileName(symbol.path)}:{symbol.lines.start}
      </CodeRefLink>
      {symbol.overlay && symbol.overlay.length > 0 && (
        <ul className="code-overlay-notes" aria-label="Overlay notes">
          {symbol.overlay.map((note, i) => {
            // A note joined to another declaration (by name) names it: a reference to that symbol
            const about =
              note.symbol && note.symbol !== symbol.id
                ? refAt(sha, { symbol: note.symbol })
                : note.path && note.path !== symbol.path
                  ? refAt(sha, { path: note.path })
                  : undefined
            return (
              <li key={i} className={note.stale ? 'code-overlay-stale' : undefined}>
                <span className="code-overlay-kind">
                  {revealInvisible(`${note.module} · ${note.kind}`)}
                  {note.stale ? ' · stale' : ''}
                  {note.byName ? ' · by name' : ''}
                </span>
                <span className="code-overlay-text">{revealInvisible(note.text)}</span>
                {about && <CodeRefLink codeRef={about} compact what="Overlay note on" />}
              </li>
            )
          })}
        </ul>
      )}
    </div>
  )
}

function OverridesList({ sha, symbol }: { sha: string; symbol: string }) {
  const overrides = useOverrides(sha, symbol)
  return (
    <Answer query={overrides} what="overrides">
      {(data) => <OverridesView sha={sha} data={data} />}
    </Answer>
  )
}

function OverridesView({
  sha,
  data,
}: {
  sha: string
  data: NonNullable<ReturnType<typeof useOverrides>['data']>
}) {
  const refAt = useRefAt()
  if (notReady(data.index)) return <IndexNotice index={data.index} />
  return (
    <>
      {data.overrides.length === 0 ? (
        <p className="code-empty">No overrides: it overrides nothing and nothing overrides it.</p>
      ) : (
        <ul className="code-site-list">
          {data.overrides.map((s) => (
            <li key={s.id} className="code-site" data-symbol={s.id}>
              <CodeRefLink
                codeRef={declarationRef(
                  refAt,
                  sha,
                  s.id,
                  s.path,
                  s.namePosition?.line ?? s.lines.start,
                )}
                className="code-site-link"
                what={s.id}
              >
                <span className="code-site-name">{shortSymbol(s.id)}</span>
                <span className="code-site-where">
                  {fileName(s.path)}:{s.lines.start}
                </span>
              </CodeRefLink>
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

function PathSteps({ sha, path }: { sha: string; path: EntryPath }) {
  const refAt = useRefAt()
  return (
    <ol className="code-entry-steps">
      {path.steps.map((step, i) => (
        <li
          key={i}
          className={`code-confidence-${step.confidence.toLowerCase()}`}
          data-symbol={step.caller}
        >
          <CodeRefLink
            codeRef={refAt(sha, {
              path: step.path,
              lines: { start: step.line, end: step.line },
              symbol: step.caller,
              callee: step.callee,
            })}
            className="code-site-link"
            what={step.caller}
          >
            {shortSymbol(step.caller)}
          </CodeRefLink>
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
}: {
  sha: string
  result: EntryPaths
  tests: boolean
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
            {/* The coverage notes are shown above, and the app no longer repeats them here (FIX-23) */}
            <EmptyReasons reasons={result.emptyReasons} />
          </>
        )
      ) : (
        <ul className="code-entry-paths">
          {paths.map((p, i) => (
            <li key={`${p.entryPoint.symbol}:${i}`} data-symbol={p.entryPoint.symbol}>
              <span className="code-entry-badge">{p.entryPoint.displayName}</span>
              {p.entryPoint.crossCutting && <span className="code-note-inline">cross-cutting</span>}
              <PathSteps sha={sha} path={p} />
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

function ReferenceList({ target }: { target: CodePosition }) {
  const references = useReferences(target)
  return (
    <Answer query={references} what="references">
      {(data) => <ReferencesView target={target} data={data} />}
    </Answer>
  )
}

function ReferencesView({
  target,
  data,
}: {
  target: CodePosition
  data: NonNullable<ReturnType<typeof useReferences>['data']>
}) {
  const refAt = useRefAt()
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
              <CodeRefLink
                codeRef={refAt(target.sha, {
                  path: r.path,
                  lines: { start: r.line, end: r.line },
                  symbol: r.from,
                  ...(data.symbol ? { callee: data.symbol } : {}),
                })}
                className="code-site-link"
                what={`Reference from ${r.from}`}
              >
                <span className="code-site-name">{shortSymbol(r.from)}</span>
                <span className="code-site-where">
                  {fileName(r.path)}:{r.line}
                </span>
              </CodeRefLink>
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
export function SymbolPanel({ target, focus }: SymbolPanelProps) {
  const scope = useNoteScope()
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

  // A failed ask again sits over the answer already shown, never in its place (F23-4)
  const definitionNotice = definition.isError ? (
    <CodeErrorNotice
      error={definition.error}
      what="symbol here"
      retry={() => void definition.refetch()}
    />
  ) : null
  let body: ReactNode
  if (!target) {
    body = <p className="code-empty">Click a name in the code to see its symbol here.</p>
  } else if (definition.data === undefined) {
    body = definitionNotice ?? <p className="code-loading">Looking up the symbol...</p>
  } else if (notReady(definition.data.index)) {
    body = (
      <>
        {definitionNotice}
        <IndexNotice index={definition.data.index} />
      </>
    )
  } else if (!symbol) {
    body = (
      <>
        {definitionNotice}
        <IndexNotice index={definition.data.index} />
        <p className="code-empty">{NO_SYMBOL_TEXT}</p>
      </>
    )
  } else {
    body = (
      <>
        {definitionNotice}
        <IndexNotice index={definition.data.index} />
        {section('symbol', 'Signature and docs', <SymbolCard symbol={symbol} sha={sha} />)}
        {scope &&
          section(
            'note',
            'Notes',
            <NotesSection
              pr={scope.pr}
              sha={sha}
              symbol={symbol}
              adding={focus?.section === 'note' ? focus.nonce : undefined}
            />,
          )}
        {section(
          'callers',
          'Callers',
          <Answer query={callers} what="callers">
            {(data) => <CallSiteList sha={sha} result={data} direction="callers" />}
          </Answer>,
        )}
        {section(
          'callees',
          'Callees',
          <Answer query={callees} what="callees">
            {(data) => <CallSiteList sha={sha} result={data} direction="callees" />}
          </Answer>,
        )}
        {section('overrides', 'Overrides', <OverridesList sha={sha} symbol={symbol.id} />)}
        {section(
          'tests',
          'Tests',
          <Answer query={entryPaths} what="tests">
            {(data) => <EntryPathList sha={sha} result={data} tests />}
          </Answer>,
        )}
        {section(
          'entryPaths',
          'Entry points',
          <Answer query={entryPaths} what="entry points">
            {(data) => <EntryPathList sha={sha} result={data} tests={false} />}
          </Answer>,
        )}
        {section(
          'hierarchy',
          'Call hierarchy',
          <CallHierarchy
            key={symbol.id}
            root={{ sha, symbol: symbol.id, path: symbol.path, line: symbol.lines.start }}
          />,
        )}
        {section('references', 'References', <ReferenceList target={target} />)}
      </>
    )
  }

  return (
    <aside className="code-panel" aria-label="Symbol">
      {body}
    </aside>
  )
}
