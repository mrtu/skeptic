// Typed annotations on code (docs/design/code-refs-and-annotations.md §3): one page per PR head, a registry of kinds
// with a renderer per surface (diff zone, gutter mark, tree badge, list row), and the one filter
export {
  annotationKeys,
  fetchAnnotationPage,
  fetchFileAnnotations,
  useAnnotationPage,
  useFileAnnotations,
  useHeldAnnotationPage,
  type HeldPage,
} from './api'
export { AddNote, AddNoteForm, noteTargetText, type AddNoteFormProps } from './AddNoteForm'
export {
  NOTE_KIND_WORDS,
  NOTE_KINDS,
  NOTE_TEXT_MAX,
  NoteRefused,
  NoteScopeContext,
  noteErrors,
  noteSide,
  postGraphNote,
  prOfLocation,
  useAddGraphNote,
  useNoteScope,
  USER_NOTES_FLAG,
  useUserNotes,
  type NewGraphNote,
  type NoteKind,
  type NoteScope,
  type NoteTarget,
} from './notes'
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
  strongestTone,
  unavailableSources,
  zoneId,
} from './place'
export { kindSpec, registerKind, registeredKinds } from './registry'
export { HINT_LABELS, kindWord, SourceMark, StateBadges, STATUS_WORDS } from './renderers'
export type {
  Annotation,
  AnnotationPage,
  AnnotationTarget,
  FileAnnotations,
  FlowSurface,
  Tone,
  KindCount,
  KindSpec,
  LineTarget,
  PlacedAnnotation,
  Surface,
} from './types'
import './annotations.css'
