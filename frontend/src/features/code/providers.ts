import {
  fetchCallees,
  fetchCallers,
  fetchDefinition,
  fetchHover,
  fetchOverrides,
  fetchReferences,
} from './api'
import { parseCodeUri, type UriParts } from './location'
import { codeBlock, escapeMarkdown } from './markdown'
import { indexProblem } from './symbols'
import type { CallSites, CodePosition, CodeSymbol } from './types'

/**
 * Monaco providers backed by `/api/code` (DESIGN §11.3). They are written against the few shapes they read, not
 * against Monaco, so they test without an editor and keep Monaco out of every chunk but the editor's.
 */

export interface Binding {
  sha: string
  path: string
}

export interface ModelLike<U> {
  uri: U
}

export interface PositionLike {
  lineNumber: number
  column: number
}

export interface RangeLike {
  startLineNumber: number
  startColumn: number
  endLineNumber: number
  endColumn: number
}

export interface LocationLike<U> {
  uri: U
  range: RangeLike
}

export interface MarkdownLike {
  value: string
  isTrusted: false
  supportHtml: false
}

export interface HoverLike {
  contents: MarkdownLike[]
}

export interface ProviderDeps<U extends UriParts> {
  /** The model URI for a file at a commit. */
  toUri(sha: string, path: string): U
  /**
   * Makes sure an editor model holds the file, so a peek can show it. False when it could not be loaded, and
   * the location is then left out of a peek.
   */
  ensureModel(sha: string, path: string): Promise<boolean>
}

/** At most this many other files are loaded to show references or overrides in a peek. */
export const MAX_PEEK_FILES = 20

const bindings = new Map<string, Binding>()

/**
 * Ties an editor model to a file at a commit. Models of the code screen carry the commit in their URI. Others,
 * such as the two sides of the PR diff editor, are bound here. Returns the function that unbinds.
 */
export function bindModel(uri: { toString(): string }, binding: Binding): () => void {
  const key = uri.toString()
  bindings.set(key, { ...binding })
  return () => {
    if (bindings.get(key)?.sha === binding.sha && bindings.get(key)?.path === binding.path) {
      bindings.delete(key)
    }
  }
}

/** The file and commit a model shows, or undefined for a model that is not code at a commit. */
export function bindingOf(model: ModelLike<UriParts>): Binding | undefined {
  return bindings.get(String(model.uri)) ?? parseCodeUri(model.uri)
}

function positionIn(model: ModelLike<UriParts>, position: PositionLike): CodePosition | undefined {
  const binding = bindingOf(model)
  if (!binding) return undefined
  return { ...binding, line: position.lineNumber, column: position.column }
}

/** Where a symbol's name is, else the first line of its declaration. */
export function symbolRange(symbol: CodeSymbol): RangeLike {
  const name = symbol.namePosition
  if (name) {
    return {
      startLineNumber: name.line,
      startColumn: name.column,
      endLineNumber: name.line,
      endColumn: Math.max(name.endColumn, name.column + 1),
    }
  }
  return {
    startLineNumber: symbol.lines.start,
    startColumn: 1,
    endLineNumber: symbol.lines.start,
    endColumn: 1,
  }
}

const markdown = (value: string): MarkdownLike => ({ value, isTrusted: false, supportHtml: false })

/** The URI for a place: the model's own when it is the same file, so a jump stays in the editor. */
function uriFor<U extends UriParts>(
  deps: ProviderDeps<U>,
  model: ModelLike<U>,
  at: Binding,
  target: Binding,
): U {
  return at.sha === target.sha && at.path === target.path
    ? model.uri
    : deps.toUri(target.sha, target.path)
}

/**
 * Loads the other files a peek needs, at most {@link MAX_PEEK_FILES}, and returns the paths it may show. The
 * model's own file is always shown.
 */
async function loadable<U extends UriParts>(
  deps: ProviderDeps<U>,
  at: Binding,
  paths: string[],
): Promise<Set<string>> {
  const others = [...new Set(paths)].filter((p) => p !== at.path).slice(0, MAX_PEEK_FILES)
  const loaded = await Promise.all(
    others.map(async (path) =>
      (await deps.ensureModel(at.sha, path).catch(() => false)) ? path : undefined,
    ),
  )
  return new Set([at.path, ...loaded.filter((p): p is string => p !== undefined)])
}

export function createDefinitionProvider<U extends UriParts>(deps: ProviderDeps<U>) {
  return {
    async provideDefinition(
      model: ModelLike<U>,
      position: PositionLike,
    ): Promise<LocationLike<U>[]> {
      const at = positionIn(model, position)
      if (!at) return []
      const definition = await fetchDefinition(at).catch(() => undefined)
      const symbol = definition?.symbol
      if (!symbol) return []
      if (
        symbol.path !== at.path &&
        !(await deps.ensureModel(at.sha, symbol.path).catch(() => false))
      ) {
        return []
      }
      return [
        {
          uri: uriFor(deps, model, at, { sha: at.sha, path: symbol.path }),
          range: symbolRange(symbol),
        },
      ]
    },
  }
}

/** The hover card: signature as code, Javadoc and notes as escaped text. Nothing from the API is Markdown. */
export function hoverContents(
  result: Awaited<ReturnType<typeof fetchHover>>,
): MarkdownLike[] | undefined {
  const problem = indexProblem(result.index)
  if (problem?.level === 'none') return [markdown(escapeMarkdown(problem.text))]
  const hover = result.hover
  if (!hover) return undefined
  const contents = [markdown(codeBlock(hover.signature, 'java'))]
  const javadoc = hover.javadoc ?? hover.symbol.javadoc
  if (javadoc && javadoc.trim() !== '') contents.push(markdown(escapeMarkdown(javadoc.trim())))
  const entry = hover.symbol.entryPoint
  if (entry) {
    // The display name carries the kind, for example "GraphQL mutation `updateExperiment`" (DESIGN §9.5)
    contents.push(markdown(escapeMarkdown(`Entry point: ${entry.displayName}`)))
  }
  contents.push(markdown(escapeMarkdown(`${hover.symbol.path}:${hover.symbol.lines.start}`)))
  if (problem) contents.push(markdown(escapeMarkdown(problem.text)))
  return contents
}

export function createHoverProvider() {
  return {
    async provideHover(
      model: ModelLike<UriParts>,
      position: PositionLike,
    ): Promise<HoverLike | undefined> {
      const at = positionIn(model, position)
      if (!at) return undefined
      const result = await fetchHover(at).catch(() => undefined)
      const contents = result && hoverContents(result)
      return contents ? { contents } : undefined
    },
  }
}

export function createReferenceProvider<U extends UriParts>(deps: ProviderDeps<U>) {
  return {
    async provideReferences(
      model: ModelLike<U>,
      position: PositionLike,
    ): Promise<LocationLike<U>[]> {
      const at = positionIn(model, position)
      if (!at) return []
      const result = await fetchReferences(at).catch(() => undefined)
      if (!result || result.index.state !== 'READY') return []
      const shown = await loadable(
        deps,
        at,
        result.references.map((r) => r.path),
      )
      return result.references
        .filter((r) => shown.has(r.path))
        .map((r) => ({
          uri: uriFor(deps, model, at, { sha: at.sha, path: r.path }),
          range: {
            startLineNumber: r.line,
            startColumn: r.column,
            endLineNumber: r.endLine ?? r.line,
            endColumn: r.endColumn ?? r.column + 1,
          },
        }))
    },
  }
}

/** Implementations and overrides (⌘F12): what the symbol overrides and every override of it. */
export function createImplementationProvider<U extends UriParts>(deps: ProviderDeps<U>) {
  return {
    async provideImplementation(
      model: ModelLike<U>,
      position: PositionLike,
    ): Promise<LocationLike<U>[]> {
      const at = positionIn(model, position)
      if (!at) return []
      const definition = await fetchDefinition(at).catch(() => undefined)
      const symbol = definition?.symbol
      if (!symbol) return []
      const result = await fetchOverrides(at.sha, symbol.id).catch(() => undefined)
      if (!result || result.index.state !== 'READY') return []
      const shown = await loadable(
        deps,
        at,
        result.overrides.map((s) => s.path),
      )
      return result.overrides
        .filter((s) => shown.has(s.path))
        .map((s) => ({
          uri: uriFor(deps, model, at, { sha: at.sha, path: s.path }),
          range: symbolRange(s),
        }))
    },
  }
}

/** A node of the call hierarchy: a symbol at a commit. */
export interface CallHierarchyItem {
  sha: string
  symbol: string
  /** Where it is called from or declared, when known. */
  path?: string
  line?: number
}

/** The calls between an item and one other symbol, with every site and its confidence and "via" mark. */
export interface HierarchyCall {
  item: CallHierarchyItem
  sites: CallSites['sites']
}

/** One level of the hierarchy, with what the answer says about its own completeness. */
export interface HierarchyLevel {
  index: CallSites['index']
  calls: HierarchyCall[]
  truncated: boolean
  declared?: boolean
  emptyReasons?: string[]
}

function group(sha: string, sites: CallSites['sites'], key: 'caller' | 'callee'): HierarchyCall[] {
  const calls = new Map<string, HierarchyCall>()
  for (const site of sites) {
    const symbol = site[key]
    let call = calls.get(symbol)
    if (!call) {
      call = { item: { sha, symbol, path: site.path, line: site.line }, sites: [] }
      calls.set(symbol, call)
    }
    call.sites.push(site)
  }
  return [...calls.values()]
}

const level = (sha: string, result: CallSites, key: 'caller' | 'callee'): HierarchyLevel => ({
  index: result.index,
  calls: group(sha, result.sites, key),
  truncated: result.truncated,
  ...(result.declared !== undefined ? { declared: result.declared } : {}),
  ...(result.emptyReasons ? { emptyReasons: result.emptyReasons } : {}),
})

/**
 * Call hierarchy (⌥⇧H), shaped like VS Code's provider, which Monaco lacks: prepare at a position, then
 * incoming calls (direct callers, dispatch expanded and marked "via") and outgoing calls, one level at a time.
 * A site's path and line are where the call is written, for both directions.
 */
export function createCallHierarchyProvider() {
  return {
    async prepare(
      model: ModelLike<UriParts>,
      position: PositionLike,
    ): Promise<CallHierarchyItem | undefined> {
      const at = positionIn(model, position)
      if (!at) return undefined
      const symbol = (await fetchDefinition(at).catch(() => undefined))?.symbol
      return (
        symbol && { sha: at.sha, symbol: symbol.id, path: symbol.path, line: symbol.lines.start }
      )
    },
    async incomingCalls(item: CallHierarchyItem): Promise<HierarchyLevel> {
      return level(item.sha, await fetchCallers(item.sha, item.symbol, 1), 'caller')
    },
    async outgoingCalls(item: CallHierarchyItem): Promise<HierarchyLevel> {
      return level(item.sha, await fetchCallees(item.sha, item.symbol), 'callee')
    },
  }
}
