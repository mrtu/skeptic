import type { UseQueryResult } from '@tanstack/react-query'
import type { ReactNode } from 'react'
import { BUSY_TEXT, CodeError } from '../api'
import { fileName } from '../location'
import { confidenceLabel, shortSymbol, viaLabel } from '../symbols'
import type { CallSite, CallSites } from '../types'
import { AddNote } from '../../annotations'
import { CodeRefLink, useRefAt } from '../../refs'
import { IndexNotice, notReady } from './IndexNotice'

/** Why an empty search is not dead code, when the app sent no reasons of its own (DESIGN §9.4). */
export const FALLBACK_REASONS = [
  'Not proof of dead code: the index sees only calls written in Java source at this commit.',
  'Reflection, Spring or framework wiring and unresolved types all call code without a call edge.',
]

/**
 * Why a list may be cut: at its size limit, or at its time limit, since FIX-22 ends a long search `truncated`
 * after 20 s. Either way more may exist.
 */
export const CUT_REASON = 'the search stopped at its size or time limit'

/** One call site: who calls whom, where, how sure the index is, and the "via" mark of a dispatch call. */
export function CallSiteRow({
  sha,
  site,
  other,
}: {
  sha: string
  site: CallSite
  other: 'caller' | 'callee'
}) {
  const symbol = site[other]
  const refAt = useRefAt()
  const via = viaLabel(site)
  const entry = site.callerEntryPoint
  return (
    <li
      className={`code-site code-confidence-${site.confidence.toLowerCase()}`}
      data-symbol={symbol}
    >
      <CodeRefLink
        codeRef={refAt(sha, {
          path: site.path,
          lines: { start: site.line, end: site.line },
          symbol: site.caller,
          callee: site.callee,
        })}
        className="code-site-link"
        what={`Call ${other === 'caller' ? 'from' : 'to'} ${symbol}`}
      >
        <span className="code-site-name">{shortSymbol(symbol)}</span>
        <span className="code-site-where">
          {fileName(site.path)}:{site.line}
        </span>
      </CodeRefLink>
      {via && (
        <span className="code-via" title={confidenceLabel(site.confidence)}>
          {via}
        </span>
      )}
      {site.confidence === 'NAME' && (
        <span className="code-name-match" title={confidenceLabel(site.confidence)}>
          name match
        </span>
      )}
      {other === 'caller' && entry && (
        <span className="code-entry-badge" title={entry.displayName}>
          {entry.displayName}
        </span>
      )}
      {site.depth > 1 && <span className="code-depth">{site.depth} hops</span>}
      {/* A note on this one call (REF-5): shown only in a PR's scope */}
      {site.depth === 1 && (
        <AddNote
          compact
          sha={sha}
          target={{ caller: site.caller, callee: site.callee, line: site.line }}
        />
      )}
    </li>
  )
}

/**
 * A failed read, said plainly. A 404 is the index not knowing the symbol, not a broken app. A busy index (FIX-20)
 * is no answer at all: it says so and offers to ask again.
 */
export function CodeErrorNotice({
  error,
  what,
  retry,
}: {
  error: Error
  what: string
  retry?: () => void
}) {
  if (error instanceof CodeError && error.busy) {
    return (
      <div className="code-busy" role="status">
        <p>{BUSY_TEXT}</p>
        {retry && (
          <button type="button" onClick={retry}>
            Try again
          </button>
        )}
      </div>
    )
  }
  if (error instanceof CodeError && error.status === 404) {
    return (
      <p className="code-empty" role="status">
        The index does not know this symbol at this commit, so it has no {what}.
      </p>
    )
  }
  return (
    <p className="code-error" role="alert">
      {error.message}
    </p>
  )
}

/**
 * An answer from the index, drawn from its data whenever there is some: a failed ask again (a busy index on a
 * window focus, say) puts its notice over the answer and never takes the answer off the screen (wave UXa review,
 * F23-4, as NX-1 did for the file). With no data yet, the notice or "Loading".
 */
export function Answer<T>({
  query,
  what,
  children,
}: {
  query: Pick<UseQueryResult<T, Error>, 'data' | 'error' | 'refetch'>
  what: string
  children: (data: T) => ReactNode
}) {
  const notice = query.error ? (
    <CodeErrorNotice error={query.error} what={what} retry={() => void query.refetch()} />
  ) : null
  if (query.data === undefined) return notice ?? <p className="code-loading">Loading {what}...</p>
  return (
    <>
      {notice}
      {children(query.data)}
    </>
  )
}

/** Why an empty list is not an answer that the code is unused. */
export function EmptyReasons({ reasons }: { reasons: string[] | undefined }) {
  const list = reasons && reasons.length > 0 ? reasons : FALLBACK_REASONS
  return (
    <ul className="code-empty-reasons" aria-label="Possible reasons">
      {list.map((reason, i) => (
        <li key={i}>{reason}</li>
      ))}
    </ul>
  )
}

/**
 * Callers or callees as the app answered them, with every state said plainly: not indexed, nothing found and
 * why, a list cut at a limit, an undeclared symbol and a cross-cutting one.
 */
export function CallSiteList({
  sha,
  result,
  direction,
}: {
  sha: string
  result: CallSites
  direction: 'callers' | 'callees'
}) {
  if (notReady(result.index)) return <IndexNotice index={result.index} />
  const other = direction === 'callers' ? 'caller' : 'callee'
  return (
    <div className="code-sites">
      <IndexNotice index={result.index} />
      {result.declared === false && (
        <p className="code-note">
          The index has no declaration of this symbol (a JDK, library or unresolved one), so only
          calls written in the indexed sources are listed.
        </p>
      )}
      {result.crossCutting && (
        <p className="code-note">
          Cross-cutting: this symbol wraps {result.crossCutting.wraps ?? 'many'} entry points
          {result.crossCutting.kind ? ` (${result.crossCutting.kind})` : ''}, so they are not traced
          one by one.
        </p>
      )}
      {result.sites.length === 0 ? (
        <>
          <p className="code-empty" role="status">
            No {direction} found.
          </p>
          {direction === 'callers' && <EmptyReasons reasons={result.emptyReasons} />}
        </>
      ) : (
        <ul className="code-site-list">
          {result.sites.map((site, i) => (
            <CallSiteRow
              key={`${site[other]}:${site.path}:${site.line}:${i}`}
              sha={sha}
              site={site}
              other={other}
            />
          ))}
        </ul>
      )}
      {result.truncated && (
        <p className="code-truncated" role="status">
          More {direction} may exist than are listed: {CUT_REASON}.
        </p>
      )}
    </div>
  )
}
