/** A coloured run of a line: its start and end in the line, and the class that colours it (`tok-*`). */
export type Token = readonly [from: number, to: number, className: string]

/** One line of a parsed side: its text as parsed, so a line whose text differs is left plain, and its runs. */
export interface LineTokens {
  readonly text: string
  readonly tokens: readonly Token[]
}

/** A side's coloured lines by line number. Lines it does not hold stay plain. */
export type SideTokens = ReadonlyMap<number, LineTokens>

/**
 * How far a file's colours are (UX-14), on the table as `data-highlight`:
 * - `off`: not a language the diff colours, or not asked for
 * - `pending`: the lines show plain while the parser loads and runs
 * - `done`: the lines carry their colours
 * - `large`: over the size bound, left plain, the header says so
 * - `failed`: the parser could not load or run, left plain
 */
export type HighlightStatus = 'off' | 'pending' | 'done' | 'large' | 'failed'

export interface Highlight {
  status: HighlightStatus
  base?: SideTokens
  head?: SideTokens
}

/**
 * What the light diff needs to read a file's sides: its path, the change, and the commits the diff was taken
 * between. Without a commit, or when its file cannot be read, a side is parsed from the hunks' lines alone.
 */
export interface HighlightSource {
  path: string
  basePath?: string
  change: 'ADDED' | 'MODIFIED' | 'DELETED' | 'RENAMED' | 'COPIED'
  head?: string
  mergeBase?: string
}
