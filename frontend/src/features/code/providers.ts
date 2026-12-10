import {
  BUSY_TEXT,
  CodeError,
  fetchCallees,
  fetchCallers,
  fetchDefinition,
  fetchHover,
} from './api'
import { parseCodeUri, type UriParts } from './location'
import { codeBlock, escapeMarkdown } from './markdown'
import { indexProblem } from './symbols'
import type { CallSites, CodePosition, CodeSymbol, Definition } from './types'

export { BUSY_TEXT }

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

/** What F12 says at a position the index has no symbol for (FIX-20: a local, a parameter or a keyword too). */
export const NO_SYMBOL_TEXT =
  'No indexed symbol here: a local, a parameter or a keyword, or a JDK, library or unresolved symbol.'

/** How long F12's answer waits for the Monaco jump it starts. */
const HANDOFF_MS = 2000

/**
 * F12's answer for the jump it starts. `answered` is stamped when the answer arrives, not when it was asked: an
 * answer slower than the hand-off was otherwise asked for again, and that ask could be busy (wave UXa review, F23-3).
 */
let primed: { key: string; answered?: number; answer: Promise<Definition> } | undefined

const positionKey = (at: CodePosition) => `${at.sha}\n${at.path}\n${at.line}\n${at.column}`

/**
 * The answer F12 got, taken once by the Monaco jump it starts for the same place (wave M3b review: F12 asked
 * `/definition` twice, and a failed second ask made Monaco say "No definition found" after all). Any other ask, a
 * ⌘-click say, goes to the app.
 */
function takePrimed(at: CodePosition, now: number): Promise<Definition> | undefined {
  const entry = primed
  primed = undefined
  // Still on its way, or arrived within the hand-off
  return entry &&
    entry.key === positionKey(at) &&
    (entry.answered === undefined || now - entry.answered < HANDOFF_MS)
    ? entry.answer
    : undefined
}

/** The declaration at a position, or why there is none, in words for the editor to show. */
export type DefinitionAnswer = { symbol: CodeSymbol } | { message: string }

/**
 * The definition at a position, or why there is none: the commit is not indexed, the index is busy, the request
 * failed, or no symbol is there. Go to and peek definition say this instead of Monaco's "No definition found"
 * (UI4-2).
 */
export async function explainDefinition(at: CodePosition): Promise<DefinitionAnswer> {
  let definition
  try {
    const answer = fetchDefinition(at)
    const entry: NonNullable<typeof primed> = { key: positionKey(at), answer }
    primed = entry
    definition = await answer
    entry.answered = Date.now()
  } catch (error) {
    // No jump follows a failure: nothing may take the failed answer
    primed = undefined
    if (error instanceof CodeError && error.busy) return { message: BUSY_TEXT }
    return { message: 'Could not look up the definition: the request failed.' }
  }
  const problem = indexProblem(definition.index)
  if (problem?.level === 'none') return { message: problem.text }
  return definition.symbol ? { symbol: definition.symbol } : { message: NO_SYMBOL_TEXT }
}

export function createDefinitionProvider<U extends UriParts>(deps: ProviderDeps<U>) {
  return {
    async provideDefinition(
      model: ModelLike<U>,
      position: PositionLike,
    ): Promise<LocationLike<U>[]> {
      const at = positionIn(model, position)
      if (!at) return []
      const definition = await (takePrimed(at, Date.now()) ?? fetchDefinition(at)).catch(
        () => undefined,
      )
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
      let result
      try {
        result = await fetchHover(at)
      } catch (error) {
        // A busy index is never shown as no hover (FIX-20)
        return error instanceof CodeError && error.busy
          ? { contents: [markdown(escapeMarkdown(BUSY_TEXT))] }
          : undefined
      }
      const contents = hoverContents(result)
      return contents ? { contents } : undefined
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
