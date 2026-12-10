import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { fileName } from '../location'
import {
  createCallHierarchyProvider,
  type CallHierarchyItem,
  type HierarchyCall,
} from '../providers'
import { confidenceLabel, shortSymbol, viaLabel } from '../symbols'
import { CodeErrorNotice, CUT_REASON, EmptyReasons, type Navigate } from './CallSiteList'
import { IndexNotice, notReady } from './IndexNotice'

const provider = createCallHierarchyProvider()

export type HierarchyDirection = 'incoming' | 'outgoing'

/** Levels below the root shown before the user must open a node: a tree can grow without end. */
const MAX_DEPTH = 8

function Level({
  item,
  direction,
  ancestors,
  onNavigate,
}: {
  item: CallHierarchyItem
  direction: HierarchyDirection
  ancestors: ReadonlySet<string>
  onNavigate: Navigate
}) {
  const level = useQuery({
    queryKey: ['code', 'hierarchy', direction, item.sha, item.symbol],
    queryFn: () =>
      direction === 'incoming' ? provider.incomingCalls(item) : provider.outgoingCalls(item),
    retry: false,
  })
  const what = direction === 'incoming' ? 'callers' : 'callees'
  // From the data whenever there is some: a failed ask again is a notice over it (F23-4)
  const notice = level.isError ? (
    <CodeErrorNotice error={level.error} what={what} retry={() => void level.refetch()} />
  ) : null
  const { data } = level
  if (data === undefined) return notice ?? <p className="code-loading">Loading {what}...</p>
  if (notReady(data.index)) {
    return (
      <>
        {notice}
        <IndexNotice index={data.index} />
      </>
    )
  }
  return (
    <>
      {notice}
      {data.calls.length === 0 ? (
        <>
          <p className="code-empty">No {what} found.</p>
          {direction === 'incoming' && <EmptyReasons reasons={data.emptyReasons} />}
        </>
      ) : (
        <ul className="code-hierarchy-level">
          {data.calls.map((call) => (
            <Node
              key={call.item.symbol}
              call={call}
              direction={direction}
              ancestors={ancestors}
              onNavigate={onNavigate}
            />
          ))}
        </ul>
      )}
      {data.truncated && (
        <p className="code-truncated">
          More {what} may exist than are listed: {CUT_REASON}.
        </p>
      )}
    </>
  )
}

function Node({
  call,
  direction,
  ancestors,
  onNavigate,
}: {
  call: HierarchyCall
  direction: HierarchyDirection
  ancestors: ReadonlySet<string>
  onNavigate: Navigate
}) {
  const [open, setOpen] = useState(false)
  const { item, sites } = call
  const recursive = ancestors.has(item.symbol)
  const entry = direction === 'incoming' ? sites[0]?.callerEntryPoint : undefined
  const vias = [...new Set(sites.map((s) => viaLabel(s)).filter((v): v is string => !!v))]
  const byName = sites.some((s) => s.confidence === 'NAME')
  const expandable = !recursive && ancestors.size < MAX_DEPTH
  const label = shortSymbol(item.symbol)
  return (
    <li
      className={`code-hierarchy-node${byName ? ' code-confidence-name' : ''}`}
      data-symbol={item.symbol}
    >
      <div className="code-hierarchy-row">
        {expandable ? (
          <button
            type="button"
            className="code-hierarchy-toggle"
            aria-expanded={open}
            aria-label={`${open ? 'Collapse' : 'Expand'} ${label}`}
            onClick={() => setOpen(!open)}
          >
            {open ? '▾' : '▸'}
          </button>
        ) : (
          <span className="code-hierarchy-toggle" aria-hidden="true" />
        )}
        <button
          type="button"
          className="code-site-link"
          title={item.symbol}
          onClick={() =>
            item.path && onNavigate({ sha: item.sha, path: item.path, line: item.line, label })
          }
        >
          <span className="code-site-name">{label}</span>
          {item.path && (
            <span className="code-site-where">
              {fileName(item.path)}:{item.line}
            </span>
          )}
        </button>
        {sites.length > 1 && <span className="code-depth">{sites.length} sites</span>}
        {vias.map((via) => (
          <span key={via} className="code-via" title={confidenceLabel('DISPATCH')}>
            {via}
          </span>
        ))}
        {byName && (
          <span className="code-name-match" title={confidenceLabel('NAME')}>
            name match
          </span>
        )}
        {entry && <span className="code-entry-badge">{entry.displayName}</span>}
        {recursive && <span className="code-note-inline">recursive</span>}
      </div>
      {open && (
        <Level
          item={item}
          direction={direction}
          ancestors={new Set([...ancestors, item.symbol])}
          onNavigate={onNavigate}
        />
      )}
    </li>
  )
}

/** The call hierarchy of a symbol, one level at a time, callers or callees (⌥⇧H). */
export function CallHierarchy({
  root,
  onNavigate,
}: {
  root: CallHierarchyItem
  onNavigate: Navigate
}) {
  const [direction, setDirection] = useState<HierarchyDirection>('incoming')
  return (
    <div className="code-hierarchy">
      <div className="code-hierarchy-direction" role="group" aria-label="Direction">
        <button
          type="button"
          aria-pressed={direction === 'incoming'}
          onClick={() => setDirection('incoming')}
        >
          Callers
        </button>
        <button
          type="button"
          aria-pressed={direction === 'outgoing'}
          onClick={() => setDirection('outgoing')}
        >
          Callees
        </button>
      </div>
      <Level
        key={direction}
        item={root}
        direction={direction}
        ancestors={new Set([root.symbol])}
        onNavigate={onNavigate}
      />
    </div>
  )
}
