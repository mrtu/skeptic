import type { components } from '../../api/schema'

type Schemas = components['schemas']

export type SourceFile = Schemas['SourceFile']
export type CodeSymbol = Schemas['Symbol']
export type Hover = Schemas['Hover']
export type IndexState = Schemas['IndexState']
export type Definition = Schemas['Definition']
export type HoverResult = Schemas['HoverResult']
export type References = Schemas['References']
export type Reference = Schemas['Reference']
export type CallSite = Schemas['CallSite']
export type CallSites = Schemas['CallSites']
export type Overrides = Schemas['Overrides']
export type EntryPaths = Schemas['EntryPaths']
export type EntryPath = Schemas['EntryPath']
export type EntryPoint = Schemas['EntryPoint']
export type Confidence = Schemas['Confidence']

/** A place in the code: a file at a commit, with an optional 1-based line and column. */
export interface CodeLocation {
  sha: string
  path: string
  line?: number
  column?: number
  /**
   * Set when the place is a PR page, not the code screen: the trail keeps the PR a jump left (UI4-4). The file and
   * line are where the cursor was in its diff, for the trail list.
   */
  pr?: number
  /**
   * A commit to compare the file with on the code screen: the merge-base, for a place at a PR's head reached from
   * its diff (UI4-5, wave M3b review N21-8). Not part of the place: `sameLocation` ignores it.
   */
  base?: string
}

/** A 1-based position in a file at a commit, as the `/api/code` position endpoints take it. */
export interface CodePosition {
  sha: string
  path: string
  line: number
  column: number
}
