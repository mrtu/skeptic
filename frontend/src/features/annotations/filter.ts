import { kindSpec, registeredKinds } from './registry'
import type { Annotation, Surface } from './types'

/**
 * The one annotation filter (§3.2): which kinds show and where (off, gutter mark, zone), and which sources are hidden.
 * Only what differs from the defaults is kept (Q7: findings, hints, GitHub threads, graph notes and overlay flags as
 * zones, signals, overlay notes, flow steps, impacted points and stage notes as gutter marks, proposal evidence off),
 * so the default filter is no URL parameter at all.
 */
export interface AnnotationFilter {
  /** Kinds whose surface differs from their default. */
  kinds: Readonly<Record<string, Surface>>
  /** Sources hidden on every surface. */
  hiddenSources: readonly string[]
}

export const DEFAULT_FILTER: AnnotationFilter = { kinds: {}, hiddenSources: [] }

const KIND = /^[a-z][a-z-]{0,39}$/
const SOURCE = /^[A-Z][A-Z_]{0,19}$/
const MODES: readonly Surface[] = ['off', 'gutter', 'zone']
/** The most tokens read from a URL: far more than there are kinds and sources. */
const MAX_TOKENS = 40

/** The surface a kind takes under the filter, one it allows. */
export function surfaceOf(filter: AnnotationFilter, kind: string): Surface {
  const spec = kindSpec(kind)
  const chosen = filter.kinds[kind]
  return chosen !== undefined && spec.surfaces.includes(chosen) ? chosen : spec.defaultSurface
}

/** Where an annotation shows in the diff: off when its source is hidden or its kind is. */
export function shownAs(filter: AnnotationFilter, annotation: Annotation): Surface {
  if (filter.hiddenSources.includes(annotation.source)) return 'off'
  return surfaceOf(filter, annotation.kind)
}

/** The filter with a kind's surface set, dropped from the overrides when it is the default. */
export function withSurface(
  filter: AnnotationFilter,
  kind: string,
  surface: Surface,
): AnnotationFilter {
  const kinds = { ...filter.kinds }
  if (surface === kindSpec(kind).defaultSurface) delete kinds[kind]
  else kinds[kind] = surface
  return { ...filter, kinds }
}

/** The filter with a source shown or hidden. */
export function withSource(
  filter: AnnotationFilter,
  source: string,
  shown: boolean,
): AnnotationFilter {
  const rest = filter.hiddenSources.filter((s) => s !== source)
  return { ...filter, hiddenSources: shown ? rest : [...rest, source].sort() }
}

export function isDefaultFilter(filter: AnnotationFilter): boolean {
  return Object.keys(filter.kinds).length === 0 && filter.hiddenSources.length === 0
}

/**
 * The filter from its URL form, `signal:zone,hint:off,-GITHUB`: a kind and its surface, or a hidden source. Anything
 * malformed, unknown to the kind's surfaces, or the default is dropped, never an error.
 */
export function parseFilter(text: string | undefined): AnnotationFilter {
  if (!text) return DEFAULT_FILTER
  const kinds: Record<string, Surface> = {}
  const hidden = new Set<string>()
  for (const token of text.split(',').slice(0, MAX_TOKENS)) {
    if (token.startsWith('-')) {
      const source = token.slice(1)
      if (SOURCE.test(source)) hidden.add(source)
      continue
    }
    const [kind, mode, ...more] = token.split(':')
    if (more.length > 0 || !kind || !KIND.test(kind)) continue
    if (!(MODES as readonly string[]).includes(mode ?? '')) continue
    const spec = kindSpec(kind)
    const surface = mode as Surface
    if (spec.surfaces.includes(surface) && surface !== spec.defaultSurface) kinds[kind] = surface
  }
  return { kinds, hiddenSources: [...hidden].sort() }
}

/** The canonical URL form: kinds in the registry's order, then unknown kinds by name, then hidden sources. Empty for the defaults. */
export function formatFilter(filter: AnnotationFilter): string {
  const order = new Map(registeredKinds().map((s, i) => [s.kind, i]))
  const kinds = Object.keys(filter.kinds)
    .filter((k) => KIND.test(k) && filter.kinds[k] !== kindSpec(k).defaultSurface)
    .sort((a, b) => (order.get(a) ?? 999) - (order.get(b) ?? 999) || a.localeCompare(b))
    .map((k) => `${k}:${filter.kinds[k]}`)
  const sources = [...new Set(filter.hiddenSources)]
    .filter((s) => SOURCE.test(s))
    .sort()
    .map((s) => `-${s}`)
  return [...kinds, ...sources].join(',')
}

/** The URL form, normalised: what `validateSearch` keeps. Undefined for the defaults. */
export function normaliseFilterText(value: unknown): string | undefined {
  if (typeof value !== 'string' || value.length > 2000) return undefined
  const text = formatFilter(parseFilter(value))
  return text === '' ? undefined : text
}

/** A short summary of what the filter changes, for the control's button. */
export function filterSummary(filter: AnnotationFilter): string | undefined {
  const changed = Object.keys(filter.kinds).length + filter.hiddenSources.length
  return changed === 0 ? undefined : `${changed} changed`
}
