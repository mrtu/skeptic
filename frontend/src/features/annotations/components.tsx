import { Icon } from '../../ui'
import { compareAnnotations, strongestTone } from './place'
import { kindSpec } from './registry'
import type { KindCount, PlacedAnnotation } from './types'

/** Zones under one line, each drawn by its kind's zone renderer. */
export function AnnotationZones({ items }: { items: readonly PlacedAnnotation[] }) {
  return (
    <div className="diff-zones">
      {items.map((item) => {
        const spec = kindSpec(item.annotation.kind)
        const Zone = spec.renderers.Zone
        return <Zone key={item.id} entry={item} spec={spec} />
      })}
    </div>
  )
}

/** Annotations as list rows: what a gutter mark opens. */
export function AnnotationRows({
  items,
  label,
}: {
  items: readonly PlacedAnnotation[]
  label: string
}) {
  return (
    <ul className="ann-rows" aria-label={label}>
      {items.map((item) => {
        const spec = kindSpec(item.annotation.kind)
        const Row = spec.renderers.Row
        return (
          <Row
            key={`${item.id}:${item.target}`}
            annotation={item.annotation}
            spec={spec}
            target={item.target}
          />
        )
      })}
    </ul>
  )
}

/** The words a gutter mark is named by: "3 annotations: Finding, Hint, Signal". */
export function markLabel(items: readonly PlacedAnnotation[]): string {
  const kinds = [...new Set(items.map((i) => kindSpec(i.annotation.kind).label))]
  const n = items.length
  return `${n} ${n === 1 ? 'annotation' : 'annotations'}: ${kinds.join(', ')}`
}

/**
 * A line's gutter mark (§3.2): the icon of its first annotation in the registry's order, in the strongest tone among
 * them, and a count when there are more. A press opens the line's list of rows under it.
 */
export function GutterMark({
  items,
  open,
  onToggle,
}: {
  items: readonly PlacedAnnotation[]
  open: boolean
  onToggle: () => void
}) {
  if (items.length === 0) return null
  const sorted = [...items].sort((a, b) => compareAnnotations(a.annotation, b.annotation))
  const first = sorted[0]!
  const look = kindSpec(first.annotation.kind).renderers.mark(first.annotation)
  const tone = strongestTone(
    sorted.map((i) => kindSpec(i.annotation.kind).renderers.mark(i.annotation).tone),
  )
  const label = markLabel(sorted)
  return (
    <button
      type="button"
      className={`ann-mark sk-tone-${tone}`}
      aria-label={label}
      aria-expanded={open}
      title={label}
      data-kinds={[...new Set(sorted.map((i) => i.annotation.kind))].join(' ')}
      onClick={onToggle}
    >
      <Icon name={look.icon} size={12} />
      {/* The count is drawn by CSS, so a copied selection of code never carries it */}
      {sorted.length > 1 && <span className="ann-mark-count" data-count={sorted.length} />}
    </button>
  )
}

/** A file's badges in the tree, by kind and severity, each drawn by its kind's tree renderer. */
export function TreeBadges({ counts }: { counts: readonly KindCount[] | undefined }) {
  if (!counts || counts.length === 0) return null
  return (
    <span className="tree-badges">
      {counts.map((count) => {
        const spec = kindSpec(count.kind)
        const Badge = spec.renderers.TreeBadge
        return Badge ? <Badge key={count.kind} count={count} spec={spec} /> : null
      })}
    </span>
  )
}
