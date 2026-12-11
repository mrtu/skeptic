import type { components } from '../../api/schema'

type Schemas = components['schemas']

export type CallSite = Schemas['CallSite']
export type CallSites = Schemas['CallSites']
export type Confidence = Schemas['Confidence']
export type EntryPath = Schemas['EntryPath']
export type EntryPaths = Schemas['EntryPaths']
export type EntryPoint = Schemas['EntryPoint']
export type Finding = Schemas['Finding']
export type GraphDiff = Schemas['GraphDiff']
export type GraphEdge = Schemas['Edge']
export type IndexState = Schemas['IndexState']
export type LineRange = Schemas['LineRange']
export type NewFlow = Schemas['NewFlow']
export type Proposal = Schemas['Proposal']
export type ReferenceKind = Schemas['ReferenceKind']
export type Severity = Schemas['Severity']

/** GRF-2's answer for a cross-cutting symbol, as the model reads it from `crossCutting` on either answer. */
export interface CrossCuttingAnswer {
  /** The cross-cutting symbol: the one asked about, or the nearest one above it. */
  symbol: string
  wraps?: number
  kind?: string
  note?: string
}
