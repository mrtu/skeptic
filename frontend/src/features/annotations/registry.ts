import { genericSpec, KINDS, spec } from './renderers'
import type { KindSpec } from './types'

/**
 * The frontend's registry of kinds (§3.2): each kind's renderer per surface (diff zone, gutter mark, tree badge, list
 * row) and where it shows by default. A kind the backend sends that is not registered gets the generic renderers.
 */
const registry = new Map<string, KindSpec>(KINDS.map((s) => [s.kind, s]))

/** Registers a kind, or replaces one: the renderers it leaves out are the generic ones. */
export function registerKind(options: Parameters<typeof spec>[0]): KindSpec {
  const registered = spec(options)
  registry.set(registered.kind, registered)
  return registered
}

/** A kind's spec, the generic one for a kind nobody registered. */
export function kindSpec(kind: string): KindSpec {
  return registry.get(kind) ?? genericSpec(kind)
}

/** The registered kinds, in their order. */
export function registeredKinds(): KindSpec[] {
  return [...registry.values()].sort((a, b) => a.order - b.order)
}
