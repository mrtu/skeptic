import type { ComponentType } from 'react'
import type { components } from '../../api/schema'
import type { IconName } from '../../ui'

type Schemas = components['schemas']

export type Annotation = Schemas['Annotation']
export type AnnotationKind = Schemas['AnnotationKind']
export type AnnotationData = Schemas['AnnotationData']
export type AnnotationSource = Schemas['AnnotationSource']
export type AnnotationPage = Schemas['AnnotationPage']
export type AnnotationSourceState = Schemas['AnnotationSourceState']
export type AnnotationTarget = Schemas['AnnotationTarget']
export type ResolvedRef = Schemas['ResolvedRef']
export type ContractCodeRef = Schemas['CodeRef']
export type Tone = Annotation['status']['tone']
export type Severity = Schemas['Severity']
export type Side = Schemas['Side']
export type Finding = Schemas['Finding']
export type Hint = Schemas['Hint']
export type ReviewThread = Schemas['ReviewThread']

/**
 * Where an annotation shows in the diff (`docs/design/code-refs-and-annotations.md` §3.2): nowhere, as a gutter mark
 * on its line, or as a zone under its line (which has a gutter mark too).
 */
export type Surface = 'off' | 'gutter' | 'zone'

/** How the Flow view draws a kind on a node or an edge. */
export type FlowSurface = 'off' | 'chip' | 'label'

/** One target of an annotation, placed for the diff: the zone's `data-zone` id, and how its ref was carried here. */
export interface PlacedAnnotation {
  /** The zone's id, as `data-zone` names it and a reveal asks for: `finding:<key>:<n>`, `hint:<id>`, `thread:<id>`. */
  id: string
  annotation: Annotation
  /** The index of the target in `annotation.targets`. */
  target: number
  surface: Exclude<Surface, 'off'>
}

/** A placed annotation's lines on one side of one file. */
export interface LineTarget {
  item: PlacedAnnotation
  side: Side
  start: number
  end: number
}

/** What one file of the diff carries. */
export interface FileAnnotations {
  /** Targets with lines in the file, at the head (or the merge-base for the base side). */
  lines: LineTarget[]
  /** Zone targets gone at the head (Q3): shown above the file's hunks, labelled. */
  lost: PlacedAnnotation[]
  /** Targets on the whole file, with no lines (a signal on a file). */
  file: PlacedAnnotation[]
}

/** A kind's count in one file, for its tree badge. */
export interface KindCount {
  kind: string
  count: number
  /** For findings: the worst severity among them. */
  worst?: Severity
  /** The strongest status tone among them. */
  tone: Tone
}

/** How a gutter mark draws an annotation. */
export interface MarkLook {
  icon: IconName
  tone: Tone
}

export interface ZoneProps {
  entry: PlacedAnnotation
  spec: KindSpec
}

export interface RowProps {
  annotation: Annotation
  spec: KindSpec
  /** The target the row is about, the primary one when absent. */
  target?: number
}

export interface TreeBadgeProps {
  count: KindCount
  spec: KindSpec
}

/** One renderer per surface (§3.2). */
export interface KindRenderers {
  Zone: ComponentType<ZoneProps>
  mark: (annotation: Annotation) => MarkLook
  /** None: the kind has no tree badge. */
  TreeBadge?: ComponentType<TreeBadgeProps>
  Row: ComponentType<RowProps>
}

/** A registered kind (§3.2): its words, its icon, where it may show in the diff and where it shows by default (Q7). */
export interface KindSpec {
  kind: string
  label: string
  plural: string
  icon: IconName
  /** The surfaces it may take in the diff, `off` included. A kind with no zone never shows as one. */
  surfaces: readonly Surface[]
  defaultSurface: Surface
  /** Shown in the diff at all: a kind with none (story nodes) is drawn by the Flow view only, and the filter omits it. */
  inDiff: boolean
  /**
   * How the Flow view draws it on a node or an edge (§3.2): a chip with a count, a label with its text (graph and stage
   * notes), or not at all (findings have their own severity chips there, story nodes are the nodes themselves).
   */
  flow: FlowSurface
  /** Its order in zones, marks, badges and the filter. */
  order: number
  /** Whether it was registered, or is an unknown kind drawn by the generic renderers. */
  known: boolean
  renderers: KindRenderers
}
