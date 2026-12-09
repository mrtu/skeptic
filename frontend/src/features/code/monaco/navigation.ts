// Monaco loads with the editor's lazy chunk only, never with the entry bundle (U3-2)
import '../../../monaco/setup'
// The API module, which the full editor that setup loads re-exports: one Monaco, and resolvable in tests
import * as monaco from 'monaco-editor/esm/vs/editor/editor.api.js'
import { languageOf } from '../../diff/model/placements'
import { fetchFile } from '../api'
import { codeUriParts, parseCodeUri } from '../location'
import {
  bindModel,
  bindingOf,
  createDefinitionProvider,
  createHoverProvider,
  createImplementationProvider,
  createReferenceProvider,
  type Binding,
  type ProviderDeps,
} from '../providers'
import type { CodeLocation, CodePosition } from '../types'

/** The panel views the context menu opens (DESIGN §11.3). */
export type CodeAction = 'symbol' | 'callers' | 'hierarchy' | 'callees' | 'overrides' | 'entryPaths'

export interface CodeNavigationOptions {
  /** The file and commit the editor shows. Needed when its model URI is not a code URI. */
  binding?: Binding
  /** Go to another place: the host updates its route or its focused file, and the trail. */
  onNavigate(location: CodeLocation): void
  /** Show a view of the symbol panel for the symbol at a position. */
  onAction?(action: CodeAction, position: CodePosition): void
  /** The user clicked or moved the cursor, which the symbol panel may follow. */
  onCursor?(position: CodePosition): void
  onBack?(): void
  onForward?(): void
  /** Offered in the menu only when given. */
  onCompareWithBase?(): void
  /** Offered in the menu only when given, with the selected lines. */
  onAddFinding?(lines: { start: number; end: number }): void
}

export const codeUri = (sha: string, path: string) => monaco.Uri.from(codeUriParts(sha, path))

/** Loads a file at a commit into its own model, once, so peeks and jumps can show it. */
export async function ensureModel(sha: string, path: string): Promise<boolean> {
  const uri = codeUri(sha, path)
  if (monaco.editor.getModel(uri)) return true
  const file = await fetchFile(sha, path)
  if (file.binary || file.content === undefined) return false
  if (!monaco.editor.getModel(uri)) {
    monaco.editor.createModel(file.content, languageOf(path), uri)
  }
  return true
}

const deps: ProviderDeps<monaco.Uri> = { toUri: codeUri, ensureModel }

/** Navigation handlers by editor id. The last attached or focused one takes jumps from editors it does not own. */
const handlers = new Map<string, CodeNavigationOptions>()
let lastFocused: string | undefined

let installed = false

/** Registers the providers and the editor opener once for the page. Java only: the index is Java (DESIGN §9.7). */
export function installCodeProviders(): void {
  if (installed) return
  installed = true
  monaco.languages.registerDefinitionProvider('java', createDefinitionProvider(deps))
  monaco.languages.registerHoverProvider('java', createHoverProvider())
  monaco.languages.registerReferenceProvider('java', createReferenceProvider(deps))
  monaco.languages.registerImplementationProvider('java', createImplementationProvider(deps))
  monaco.editor.registerEditorOpener({
    openCodeEditor(source, resource, selectionOrPosition) {
      const target = bindingOf({ uri: resource }) ?? parseCodeUri(resource)
      const handler =
        handlers.get(source.getId()) ?? (lastFocused ? handlers.get(lastFocused) : undefined)
      if (!target || !handler) return false
      const position =
        selectionOrPosition === undefined
          ? undefined
          : 'startLineNumber' in selectionOrPosition
            ? { line: selectionOrPosition.startLineNumber, column: selectionOrPosition.startColumn }
            : { line: selectionOrPosition.lineNumber, column: selectionOrPosition.column }
      handler.onNavigate({ ...target, ...position })
      return true
    },
  })
}

const { KeyMod, KeyCode } = monaco

/**
 * Adds code navigation to an editor: binds its model to the file at a commit when needed, and adds the §11.3
 * context menu with its shortcuts. Go to definition (F12, ⌘-click), peek definition (⌥F12), hover (⌘K ⌘I)
 * and implementations come from the providers and Monaco's own actions. Returns the function that undoes it.
 */
export function attachCodeNavigation(
  editor: monaco.editor.IStandaloneCodeEditor,
  options: CodeNavigationOptions,
): () => void {
  installCodeProviders()
  const id = editor.getId()
  handlers.set(id, options)
  lastFocused = id
  const disposables: { dispose(): void }[] = []
  let unbind: (() => void) | undefined

  const bind = () => {
    unbind?.()
    unbind = undefined
    const model = editor.getModel()
    if (model && options.binding && !parseCodeUri(model.uri)) {
      unbind = bindModel(model.uri, options.binding)
    }
  }
  bind()
  disposables.push(editor.onDidChangeModel(bind))
  disposables.push(editor.onDidFocusEditorText(() => (lastFocused = id)))

  const here = (): CodePosition | undefined => {
    const model = editor.getModel()
    const position = editor.getPosition()
    const binding = model && bindingOf(model)
    return binding && position
      ? { ...binding, line: position.lineNumber, column: position.column }
      : undefined
  }

  const panel = (
    actionId: string,
    label: string,
    action: CodeAction,
    order: number,
    keybindings: number[] = [],
    then?: string,
  ) =>
    editor.addAction({
      id: `skeptic.${actionId}`,
      label,
      keybindings,
      contextMenuGroupId: 'navigation',
      contextMenuOrder: order,
      run: (ed) => {
        const position = here()
        if (position) options.onAction?.(action, position)
        if (then) ed.trigger('skeptic', then, undefined)
      },
    })

  if (options.onAction) {
    disposables.push(
      panel(
        'docs',
        'Docs and signature',
        'symbol',
        1.6,
        [KeyMod.chord(KeyMod.CtrlCmd | KeyCode.KeyK, KeyMod.CtrlCmd | KeyCode.KeyI)],
        'editor.action.showHover',
      ),
      // Replaces Monaco's "Go to references" on ⇧F12: callers carry "via" marks a peek cannot show
      panel('findCallers', 'Find callers', 'callers', 1.7, [KeyMod.Shift | KeyCode.F12]),
      panel('callHierarchy', 'Call hierarchy', 'hierarchy', 1.8, [
        KeyMod.Alt | KeyMod.Shift | KeyCode.KeyH,
      ]),
      panel('callees', 'Show callees', 'callees', 1.9),
      panel(
        'overrides',
        'Implementations and overrides',
        'overrides',
        1.91,
        [KeyMod.CtrlCmd | KeyCode.F12],
        'editor.action.peekImplementation',
      ),
      panel('entryPaths', 'Trace to entry points', 'entryPaths', 1.92),
    )
  }

  if (options.onCompareWithBase) {
    const compare = options.onCompareWithBase
    disposables.push(
      editor.addAction({
        id: 'skeptic.compareWithBase',
        label: 'Compare with base',
        contextMenuGroupId: 'navigation',
        contextMenuOrder: 1.93,
        run: () => compare(),
      }),
    )
  }

  if (options.onAddFinding) {
    const add = options.onAddFinding
    disposables.push(
      editor.addAction({
        id: 'skeptic.addFinding',
        label: 'Add finding here',
        contextMenuGroupId: 'navigation',
        contextMenuOrder: 1.94,
        run: (ed) => {
          const selection = ed.getSelection()
          if (selection) {
            add({ start: selection.startLineNumber, end: selection.endLineNumber })
          }
        },
      }),
    )
  }

  if (options.onBack) {
    const back = options.onBack
    disposables.push(
      editor.addAction({
        id: 'skeptic.back',
        label: 'Back on the trail',
        keybindings: [KeyMod.WinCtrl | KeyCode.Minus],
        run: () => back(),
      }),
    )
  }
  if (options.onForward) {
    const forward = options.onForward
    disposables.push(
      editor.addAction({
        id: 'skeptic.forward',
        label: 'Forward on the trail',
        keybindings: [KeyMod.WinCtrl | KeyMod.Shift | KeyCode.Minus],
        run: () => forward(),
      }),
    )
  }

  if (options.onCursor) {
    const follow = options.onCursor
    disposables.push(
      editor.onDidChangeCursorPosition((event) => {
        // Only the user's own moves: a jump the host makes is not a new symbol to show
        if (event.source !== 'mouse' && event.source !== 'keyboard') return
        const position = here()
        if (position) follow(position)
      }),
    )
  }

  return () => {
    disposables.forEach((d) => d.dispose())
    unbind?.()
    if (handlers.get(id) === options) handlers.delete(id)
    if (lastFocused === id) lastFocused = undefined
  }
}
