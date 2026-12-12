// Typed annotations on code (docs/design/code-refs-and-annotations.md §3): one page per PR head, a registry of kinds
// with a renderer per surface (diff zone, gutter mark, tree badge, list row), and the one filter
export { annotationKeys, fetchAnnotationPage, useAnnotationPage, type HeldPage } from './api'
export { AnnotationActionsContext, useAnnotationActions, type AnnotationActions } from './context'
export { AnnotationRows, AnnotationZones, GutterMark, markLabel, TreeBadges } from './components'
export {
  DEFAULT_FILTER,
  formatFilter,
  isDefaultFilter,
  normaliseFilterText,
  parseFilter,
  shownAs,
  surfaceOf,
  withSource,
  withSurface,
  type AnnotationFilter,
} from './filter'
export {
  AnnotationFilterControl,
  AnnotationStatus,
  describeState,
  STATE_WORDS,
  type AnnotationFilterControlProps,
} from './FilterControl'
export {
  annotationsByPath,
  annotationsOfFile,
  badgesByPath,
  compareAnnotations,
  findingsNotOnPage,
  kindState,
  unavailableSources,
  zoneId,
} from './place'
export { kindSpec, registerKind, registeredKinds } from './registry'
export { HINT_LABELS, STATUS_WORDS } from './renderers'
export type {
  Annotation,
  AnnotationPage,
  FileAnnotations,
  KindCount,
  KindSpec,
  LineTarget,
  PlacedAnnotation,
  Surface,
} from './types'
import './annotations.css'
