import { useMemo } from 'react'
import { Button, buttonClass, Icon } from '../../ui'
import {
  DEFAULT_FILTER,
  filterSummary,
  isDefaultFilter,
  surfaceOf,
  withSource,
  withSurface,
  type AnnotationFilter,
} from './filter'
import { kindState, pageCounts, unavailableSources } from './place'
import { kindSpec, registeredKinds } from './registry'
import { shown } from './renderers'
import type { AnnotationPage, AnnotationSourceState, Surface } from './types'

const SURFACE_WORDS: Record<Surface, string> = { off: 'Off', gutter: 'Gutter', zone: 'Zone' }

const SOURCE_WORDS: Record<string, string> = {
  AGENT: 'Agent',
  USER: 'You',
  GITHUB: 'GitHub',
  OVERLAY: 'Overlay',
  INDEX: 'Index',
  ANALYSIS: 'Analysis',
}

const PROVIDER_WORDS: Record<string, string> = {
  findings: 'Findings',
  hints: 'Hints',
  threads: 'GitHub threads',
  'graph-notes': 'Graph notes',
  plan: 'Plan',
  explanation: 'Explanation',
  overlay: 'Overlay',
}

/** A provider's state said plainly (§3.4): what it means for its kinds, never "none". */
export const STATE_WORDS: Record<Exclude<AnnotationSourceState['state'], 'OK'>, string> = {
  OFF: 'off',
  NOT_RUN: 'not run at this head',
  FAILED: 'failed to load',
}

/** How the status line opens for each state. */
const STATUS_LEADS: Record<Exclude<AnnotationSourceState['state'], 'OK'>, string> = {
  FAILED: 'Failed to load',
  NOT_RUN: 'Not run at this head',
  OFF: 'Off',
}

export function providerName(source: string): string {
  return PROVIDER_WORDS[source] ?? shown(source)
}

export function sourceName(source: string): string {
  return SOURCE_WORDS[source] ?? shown(source)
}

/** "The plan: not run at this head", with its detail and the kinds it says nothing about. */
export function describeState(state: AnnotationSourceState): string {
  const kinds = state.kinds.map((k) => kindSpec(k).plural.toLowerCase()).join(', ')
  const word = state.state === 'OK' ? 'loaded' : STATE_WORDS[state.state]
  return `${providerName(state.source)}: ${word}${kinds ? ` (no ${kinds} shown)` : ''}${state.detail ? `. ${shown(state.detail)}` : ''}`
}

export interface AnnotationFilterControlProps {
  page: AnnotationPage | undefined
  filter: AnnotationFilter
  onChange: (filter: AnnotationFilter) => void
}

/**
 * The one annotation filter in the diff's toolbar (§3.2): each kind with its count and where it shows (off, gutter
 * mark, zone), the sources, and the providers that said nothing at this head. The same filter rules every surface: the
 * zones, the gutter marks and the tree's badges. It is kept in the URL (`ann=`), so a link reopens it.
 */
export function AnnotationFilterControl({ page, filter, onChange }: AnnotationFilterControlProps) {
  const counts = useMemo(() => pageCounts(page?.items ?? []), [page])
  const missing = unavailableSources(page)
  const known = new Set(registeredKinds().map((s) => s.kind))
  const kinds = [
    ...registeredKinds().filter((s) => s.inDiff),
    ...[...counts.kinds.keys()].filter((k) => !known.has(k)).map((k) => kindSpec(k)),
  ]
  const sources = [
    ...new Set([...Object.keys(SOURCE_WORDS), ...counts.sources.keys(), ...filter.hiddenSources]),
  ]
  const summary = filterSummary(filter)
  return (
    <details className="ann-filter">
      <summary
        className={buttonClass('invisible', 'sm', 'ann-filter-button')}
        aria-label={`Annotations filter${summary ? `, ${summary}` : ''}${missing.length ? `, ${missing.length} not loaded` : ''}`}
      >
        <Icon name="filter" size={12} />
        Annotations
        {summary && <span className="ann-filter-changed">{summary}</span>}
        {missing.length > 0 && <Icon name="alert" size={12} className="ann-filter-warning" />}
      </summary>
      <div className="ann-filter-panel" role="group" aria-label="Annotations filter">
        <table className="ann-filter-kinds">
          <caption>Kinds</caption>
          <tbody>
            {kinds.map((spec) => {
              const state = kindState(page, spec.kind)
              const n = counts.kinds.get(spec.kind) ?? 0
              const current = surfaceOf(filter, spec.kind)
              return (
                <tr key={spec.kind} data-kind={spec.kind}>
                  <th scope="row">
                    <Icon name={spec.icon} size={12} /> {spec.plural}
                  </th>
                  <td className="ann-filter-count">
                    {state ? (
                      <span className="ann-filter-state" data-state={state.state}>
                        {STATE_WORDS[state.state as keyof typeof STATE_WORDS]}
                      </span>
                    ) : page ? (
                      n === 0 ? (
                        'none'
                      ) : (
                        n
                      )
                    ) : (
                      '…'
                    )}
                  </td>
                  <td>
                    <span
                      className="ann-filter-surfaces"
                      role="group"
                      aria-label={`${spec.plural}: where they show`}
                    >
                      {spec.surfaces.map((surface) => (
                        <button
                          key={surface}
                          type="button"
                          className="ann-filter-surface"
                          aria-pressed={current === surface}
                          onClick={() => onChange(withSurface(filter, spec.kind, surface))}
                        >
                          {SURFACE_WORDS[surface]}
                        </button>
                      ))}
                    </span>
                  </td>
                </tr>
              )
            })}
          </tbody>
        </table>
        <div className="ann-filter-sources" role="group" aria-label="Sources">
          <span className="ann-filter-heading">Sources</span>
          {sources.map((source) => {
            const on = !filter.hiddenSources.includes(source)
            return (
              <button
                key={source}
                type="button"
                className="ann-filter-source"
                aria-pressed={on}
                onClick={() => onChange(withSource(filter, source, !on))}
              >
                {sourceName(source)}{' '}
                <span className="ann-filter-count">{counts.sources.get(source) ?? 0}</span>
              </button>
            )
          })}
        </div>
        {missing.length > 0 && (
          <ul className="ann-filter-missing" aria-label="Not loaded at this head">
            {missing.map((s) => (
              <li key={s.source} data-state={s.state}>
                {describeState(s)}
              </li>
            ))}
          </ul>
        )}
        <Button
          size="sm"
          disabled={isDefaultFilter(filter)}
          onClick={() => onChange(DEFAULT_FILTER)}
        >
          Reset to defaults
        </Button>
      </div>
    </details>
  )
}

/**
 * The page's batch status under the toolbar (§3.4): a provider that is off, has not run at this head, or failed is
 * said plainly, so its kinds' absence never reads as "none". A page that could not load at all says so too.
 */
export function AnnotationStatus({
  page,
  failed,
}: {
  page: AnnotationPage | undefined
  failed: boolean
}) {
  if (failed) {
    return (
      <p className="diff-error ann-status" role="status">
        Could not load the annotations. The diff is shown without its findings, hints and threads.
      </p>
    )
  }
  const missing = unavailableSources(page)
  const cut = Object.entries(page?.cut ?? {})
  if (missing.length === 0 && cut.length === 0) return null
  // One line per state, the providers named in it: the filter's panel has each one's detail
  const states = (['FAILED', 'NOT_RUN', 'OFF'] as const)
    .map((state) => ({ state, sources: missing.filter((s) => s.state === state) }))
    .filter((group) => group.sources.length > 0)
  return (
    <div className="ann-status" role="status">
      {states.map(({ state, sources }) => (
        <p
          key={state}
          className="ann-status-line"
          data-state={state}
          title={sources.map(describeState).join('\n')}
        >
          <Icon name={state === 'FAILED' ? 'x-circle' : 'info'} size={12} />
          {STATUS_LEADS[state]}: {sources.map((s) => providerName(s.source)).join(', ')}. Their
          kinds are not shown, which does not mean there are none.
        </p>
      ))}
      {cut.length > 0 && (
        <p className="ann-status-line" data-state="CUT">
          <Icon name="info" size={12} />
          Too many annotations: left out{' '}
          {cut.map(([kind, n]) => `${n} ${kindSpec(kind).plural.toLowerCase()}`).join(', ')}
        </p>
      )}
    </div>
  )
}
