import { AnnotationZones } from '../../annotations'
import type { ZoneItem } from '../model/zones'

// The words of hints and finding states live with the annotation renderers (REF-3): kept here for their callers
export { HINT_LABELS, STATUS_WORDS } from '../../annotations'

/**
 * The zones under one line of the diff, or above its hunks: each drawn by its kind's zone renderer from the annotation
 * registry (REF-3). Untrusted text is a text node with its invisible characters shown, or Markdown through SafeMarkdown.
 */
export function ZoneList({ items }: { items: readonly ZoneItem[] }) {
  return <AnnotationZones items={items} />
}
