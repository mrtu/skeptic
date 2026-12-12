import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import {
  CODE_MOCK_SHA,
  CODE_MOCK_UNINDEXED_SHA,
  RESOLVER_PATH,
  SERVICE_PATH,
  codeHandlers,
  codeMockFile,
} from '../../../mocks/code'
import { bindingOf } from '../providers'

/** A stand-in for the parts of Monaco the module uses: Monaco itself cannot load in happy-dom. */
const fake = vi.hoisted(() => {
  class Uri {
    readonly scheme: string
    readonly authority: string
    readonly path: string
    constructor(scheme: string, authority: string, path: string) {
      this.scheme = scheme
      this.authority = authority
      this.path = path
    }
    static from(parts: { scheme: string; authority: string; path: string }) {
      return new Uri(parts.scheme, parts.authority, parts.path)
    }
    toString() {
      return `${this.scheme}://${this.authority}${this.path}`
    }
  }
  const models = new Map<string, { uri: Uri; value: string; language: string }>()
  const state = {
    providers: [] as [string, string][],
    /** The definition provider, which Monaco's own go to and peek definition call. */
    definition: undefined as
      | undefined
      | {
          provideDefinition(
            model: unknown,
            position: { lineNumber: number; column: number },
          ): Promise<unknown[]>
        },
    opener: undefined as
      | undefined
      | {
          openCodeEditor(source: { getId(): string }, resource: Uri, selection?: unknown): boolean
        },
  }
  const KeyMod = {
    CtrlCmd: 1 << 11,
    Shift: 1 << 10,
    Alt: 1 << 9,
    WinCtrl: 1 << 8,
    chord: (first: number, second: number) => (first | (second << 16)) >>> 0,
  }
  const KeyCode = { KeyH: 38, KeyI: 39, KeyK: 41, F12: 70, Minus: 88 }
  const register = (kind: string) => (language: string, provider: unknown) => {
    state.providers.push([kind, language])
    if (kind === 'definition') state.definition = provider as typeof state.definition
    return { dispose() {} }
  }
  /** Monaco's menu registry, which the module trims, and the keybinding rules it adds. */
  const MenuId = { EditorContext: { id: 'EditorContext' }, EditorContextPeek: { id: 'Peek' } }
  const menus = {
    MenuId,
    MenuRegistry: {
      getMenuItems: (_id: unknown): { command?: { id: string }; submenu?: unknown }[] => [
        { command: { id: 'editor.action.revealDefinition' } },
        { submenu: MenuId.EditorContextPeek },
        { command: { id: 'editor.action.clipboardCopyAction' } },
      ],
    },
  }
  const keybindingRules: { keybinding: number; command: string }[] = []
  const monaco = {
    Uri,
    KeyMod,
    KeyCode,
    languages: {
      registerDefinitionProvider: register('definition'),
      registerHoverProvider: register('hover'),
      registerReferenceProvider: register('references'),
      registerImplementationProvider: register('implementation'),
    },
    editor: {
      getModel: (uri: Uri) => models.get(uri.toString()) ?? null,
      createModel: (value: string, language: string, uri: Uri) => {
        const model = { uri, value, language }
        models.set(uri.toString(), model)
        return model
      },
      addKeybindingRules: (rules: { keybinding: number; command: string }[]) => {
        keybindingRules.push(...rules)
        return { dispose() {} }
      },
      registerEditorOpener: (opener: typeof state.opener) => {
        state.opener = opener
        return { dispose() {} }
      },
    },
  }
  return { Uri, models, state, monaco, KeyMod, KeyCode, menus, keybindingRules }
})

vi.mock('monaco-editor/esm/vs/editor/editor.api.js', () => fake.monaco)
vi.mock('../../../monaco/setup', () => ({}))
vi.mock('monaco-editor/esm/vs/platform/actions/common/actions.js', () => fake.menus)

const { attachCodeNavigation, ensureModel, installCodeProviders } = await import('./navigation')
const { attachDiffNavigation } = await import('./diff')

const server = setupServer(...codeHandlers)
beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
afterEach(() => server.resetHandlers())
afterAll(() => server.close())

type Listener = (event: { source: string }) => void

interface Action {
  id: string
  label: string
  keybindings?: number[]
  contextMenuGroupId?: string
  run(editor: FakeEditor): unknown
}

let nextId = 0

/** Provider calls the fake editors started, so one test's late requests never reach the next. */
const outstanding: Promise<unknown>[] = []
afterEach(async () => {
  await Promise.all(outstanding.splice(0))
})

/** Records what the module adds to an editor, and lets the test move the cursor and fire events. */
class FakeEditor {
  readonly id = `editor-${nextId++}`
  model: { uri: InstanceType<typeof fake.Uri> } | null
  position = { lineNumber: 14, column: 20 }
  selection = { startLineNumber: 3, endLineNumber: 5 }
  actions = new Map<string, Action>()
  triggered: string[] = []
  /** What the editor's message controller was asked to show, as Monaco shows "No definition found". */
  messages: { text: string; position: { lineNumber: number; column: number } }[] = []
  cursorListeners: Listener[] = []
  modelListeners: (() => void)[] = []
  focusListeners: (() => void)[] = []
  constructor(model: FakeEditor['model']) {
    this.model = model
  }
  getId() {
    return this.id
  }
  getModel() {
    return this.model
  }
  getPosition() {
    return this.position
  }
  getSelection() {
    return this.selection
  }
  /** Monaco's own definition actions ask the definition provider, as the real editor does. */
  provided: Promise<unknown[]>[] = []
  trigger(_source: string, id: string) {
    this.triggered.push(id)
    if (id === 'editor.action.revealDefinition' || id === 'editor.action.peekDefinition') {
      const provided = fake.state.definition!.provideDefinition(this.model, this.position)
      this.provided.push(provided)
      outstanding.push(provided.catch(() => []))
    }
  }
  getContribution(id: string) {
    if (id !== 'editor.contrib.messageController') return null
    return {
      showMessage: (text: string, position: { lineNumber: number; column: number }) =>
        this.messages.push({ text, position }),
    }
  }
  addAction(action: Action) {
    this.actions.set(action.id, action)
    return { dispose: () => this.actions.delete(action.id) }
  }
  private listen<T>(list: T[], listener: T) {
    list.push(listener)
    return { dispose: () => list.splice(list.indexOf(listener), 1) }
  }
  onDidChangeCursorPosition(listener: Listener) {
    return this.listen(this.cursorListeners, listener)
  }
  onDidChangeModel(listener: () => void) {
    return this.listen(this.modelListeners, listener)
  }
  onDidFocusEditorText(listener: () => void) {
    return this.listen(this.focusListeners, listener)
  }
  run(id: string): unknown {
    return this.actions.get(id)!.run(this)
  }
}

/** The 1-based position in the middle of the first `name` on a line of a mock file. */
const at = (path: string, line: number, name: string) => ({
  lineNumber: line,
  column: codeMockFile(path)[line - 1].indexOf(name) + 2,
})

const codeModel = (path: string) => ({
  uri: fake.Uri.from({ scheme: 'skeptic-code', authority: CODE_MOCK_SHA, path: `/${path}` }),
})

function attach(
  editor: FakeEditor,
  options: Partial<Parameters<typeof attachCodeNavigation>[1]> = {},
) {
  const handlers = {
    onNavigate: vi.fn(),
    onAction: vi.fn(),
    onCursor: vi.fn(),
    onBack: vi.fn(),
    onForward: vi.fn(),
    ...options,
  }
  const detach = attachCodeNavigation(
    editor as unknown as Parameters<typeof attachCodeNavigation>[0],
    handlers,
  )
  return { handlers, detach }
}

beforeEach(() => fake.models.clear())

describe('code navigation on a Monaco editor', () => {
  it('registers the Java providers and the opener once', () => {
    installCodeProviders()
    attach(new FakeEditor(codeModel(SERVICE_PATH))).detach()
    attach(new FakeEditor(codeModel(SERVICE_PATH))).detach()
    // No reference or implementation peek: their answers can be cut or not ready, which a peek can't say, so
    // they open in the panel (UI4-2)
    expect(fake.state.providers).toEqual([
      ['definition', 'java'],
      ['hover', 'java'],
    ])
    expect(fake.state.opener).toBeDefined()
  })

  it("takes Monaco's own Go to Definition and Peek out of the menu, and their keys (N21-1)", () => {
    installCodeProviders()
    const ids = fake.menus.MenuRegistry.getMenuItems(fake.menus.MenuId.EditorContext).map(
      (item) => item.command?.id ?? 'submenu',
    )
    expect(ids).toEqual(['editor.action.clipboardCopyAction'])
    // Every key of Monaco's own navigation commands is removed, so F12, ⌥F12, ⇧F12 and ⌘F12 reach the editor's
    // own actions and the menu shows their keys
    const removed = fake.keybindingRules.map((rule) => rule.command)
    expect(removed).toEqual(
      expect.arrayContaining([
        '-editor.action.revealDefinition',
        '-editor.action.peekDefinition',
        '-editor.action.goToReferences',
        '-editor.action.goToImplementation',
      ]),
    )
    expect(fake.keybindingRules.every((rule) => rule.keybinding === 0)).toBe(true)
  })

  it('adds the §11.3 menu with its shortcuts', () => {
    const editor = new FakeEditor(codeModel(SERVICE_PATH))
    const { detach } = attach(editor)
    const { KeyMod, KeyCode } = fake
    const keys = (id: string) => editor.actions.get(`skeptic.${id}`)?.keybindings
    expect(keys('findCallers')).toEqual([KeyMod.Shift | KeyCode.F12])
    expect(keys('callHierarchy')).toEqual([KeyMod.Alt | KeyMod.Shift | KeyCode.KeyH])
    expect(keys('overrides')).toEqual([KeyMod.CtrlCmd | KeyCode.F12])
    expect(keys('goToDefinition')).toEqual([KeyCode.F12])
    expect(keys('peekDefinition')).toEqual([KeyMod.Alt | KeyCode.F12])
    expect(keys('docs')).toEqual([
      KeyMod.chord(KeyMod.CtrlCmd | KeyCode.KeyK, KeyMod.CtrlCmd | KeyCode.KeyI),
    ])
    expect(keys('back')).toEqual([KeyMod.WinCtrl | KeyCode.Minus])
    expect(keys('forward')).toEqual([KeyMod.WinCtrl | KeyMod.Shift | KeyCode.Minus])
    const menu = [...editor.actions.values()]
      .filter((a) => a.contextMenuGroupId === 'navigation')
      .map((a) => a.label)
    expect(menu).toEqual([
      'Go to definition',
      'Peek definition',
      'Docs and signature',
      'Find callers',
      'Call hierarchy',
      'Show callees',
      'Implementations and overrides',
      'Trace to entry points',
      'Find references',
    ])
    detach()
    expect(editor.actions.size).toBe(0)
  })

  it('offers Add a note only when the host offers it (the user-graph-notes flag, REF-5)', () => {
    const plain = new FakeEditor(codeModel(RESOLVER_PATH))
    attach(plain)
    expect(plain.actions.has('skeptic.addNote')).toBe(false)
    const editor = new FakeEditor(codeModel(RESOLVER_PATH))
    const { handlers } = attach(editor, { offerNote: true })
    const entry = editor.actions.get('skeptic.addNote')!
    expect(entry.label).toBe('Add a note')
    expect(entry.contextMenuGroupId).toBe('navigation')
    editor.run('skeptic.addNote')
    expect(handlers.onAction).toHaveBeenCalledWith(
      'note',
      expect.objectContaining({ path: RESOLVER_PATH }),
    )
  })

  it('offers compare with base and add finding only when the host handles them', () => {
    const editor = new FakeEditor(codeModel(SERVICE_PATH))
    const onCompareWithBase = vi.fn()
    const onAddFinding = vi.fn()
    attach(editor, { onCompareWithBase, onAddFinding })
    editor.run('skeptic.compareWithBase')
    expect(onCompareWithBase).toHaveBeenCalled()
    editor.run('skeptic.addFinding')
    expect(onAddFinding).toHaveBeenCalledWith({ start: 3, end: 5 })
    const plain = new FakeEditor(codeModel(SERVICE_PATH))
    attach(plain)
    expect(plain.actions.has('skeptic.compareWithBase')).toBe(false)
    expect(plain.actions.has('skeptic.addFinding')).toBe(false)
  })

  it('runs each panel action at the cursor', () => {
    const editor = new FakeEditor(codeModel(RESOLVER_PATH))
    const { handlers } = attach(editor)
    const here = { sha: CODE_MOCK_SHA, path: RESOLVER_PATH, line: 14, column: 20 }
    const expected: [string, string][] = [
      ['findCallers', 'callers'],
      ['callHierarchy', 'hierarchy'],
      ['callees', 'callees'],
      ['overrides', 'overrides'],
      ['entryPaths', 'entryPaths'],
      ['references', 'references'],
      ['docs', 'symbol'],
    ]
    for (const [id, action] of expected) {
      editor.run(`skeptic.${id}`)
      expect(handlers.onAction).toHaveBeenLastCalledWith(action, here)
    }
    // Docs also shows the hover. Overrides open in the panel only, which says when the list was cut
    expect(editor.triggered).toEqual(['editor.action.showHover'])
    editor.run('skeptic.back')
    editor.run('skeptic.forward')
    expect(handlers.onBack).toHaveBeenCalledTimes(1)
    expect(handlers.onForward).toHaveBeenCalledTimes(1)
  })

  it("goes to a definition the index knows with Monaco's own action", async () => {
    const editor = new FakeEditor(codeModel(SERVICE_PATH))
    attach(editor)
    editor.position = at(SERVICE_PATH, 16, 'load')
    await editor.run('skeptic.goToDefinition')
    expect(editor.triggered).toEqual(['editor.action.revealDefinition'])
    await editor.run('skeptic.peekDefinition')
    expect(editor.triggered).toEqual([
      'editor.action.revealDefinition',
      'editor.action.peekDefinition',
    ])
    expect(editor.messages).toEqual([])
  })

  it('asks the app for the definition once per F12, not again for Monaco (wave M3b review)', async () => {
    const ids = new Set<string>()
    const asked: string[] = []
    const count = ({ request, requestId }: { request: Request; requestId: string }) => {
      // The event may come more than once for one request, from each interceptor that sees it
      if (!new URL(request.url).pathname.endsWith('/definition') || ids.has(requestId)) return
      ids.add(requestId)
      asked.push(request.url)
    }
    server.events.on('request:start', count)
    try {
      const editor = new FakeEditor(codeModel(SERVICE_PATH))
      attach(editor)
      editor.position = at(SERVICE_PATH, 16, 'load')
      await editor.run('skeptic.goToDefinition')
      const [locations] = await Promise.all(editor.provided)
      // Monaco got the place from the answer F12 already had
      expect(locations).toHaveLength(1)
      expect(asked).toHaveLength(1)
      // The next F12 asks again: the index may have changed
      await editor.run('skeptic.peekDefinition')
      await Promise.all(editor.provided)
      expect(asked).toHaveLength(2)
    } finally {
      server.events.removeListener('request:start', count)
    }
  })

  it('says why F12 has no definition, instead of "No definition found"', async () => {
    const unindexed = new FakeEditor({
      uri: fake.Uri.from({
        scheme: 'skeptic-code',
        authority: CODE_MOCK_UNINDEXED_SHA,
        path: `/${SERVICE_PATH}`,
      }),
    })
    attach(unindexed)
    unindexed.position = at(SERVICE_PATH, 16, 'load')
    await unindexed.run('skeptic.goToDefinition')
    expect(unindexed.triggered).toEqual([])
    expect(unindexed.messages).toEqual([
      {
        text: expect.stringMatching(/^Commit c0de000000 is not indexed/),
        position: unindexed.position,
      },
    ])

    const editor = new FakeEditor(codeModel(SERVICE_PATH))
    attach(editor)
    // A keyword inside a body: no symbol here
    editor.position = at(SERVICE_PATH, 16, 'return')
    await editor.run('skeptic.peekDefinition')
    expect(editor.messages.map((m) => m.text)).toEqual([
      expect.stringMatching(/^No indexed symbol here/),
    ])

    server.use(
      http.get('/api/code/:sha/definition', () =>
        HttpResponse.json(
          { status: 503, code: 'INDEX_BUSY', detail: 'busy' },
          { status: 503, headers: { 'Retry-After': '1' } },
        ),
      ),
    )
    editor.position = at(SERVICE_PATH, 16, 'load')
    await editor.run('skeptic.goToDefinition')
    expect(editor.messages.at(-1)?.text).toMatch(/^The index is busy/)
    expect(editor.triggered).toEqual([])
  })

  it('binds a model without a code URI, such as a side of the diff editor, until detached', () => {
    const model = { uri: new fake.Uri('inmemory', 'model', '/3') }
    const editor = new FakeEditor(model)
    const { handlers, detach } = attach(editor, {
      binding: { sha: CODE_MOCK_SHA, path: SERVICE_PATH },
    })
    expect(bindingOf(model)).toEqual({ sha: CODE_MOCK_SHA, path: SERVICE_PATH })
    editor.run('skeptic.findCallers')
    expect(handlers.onAction).toHaveBeenCalledWith(
      'callers',
      expect.objectContaining({ path: SERVICE_PATH }),
    )
    // A new model in the same editor is bound instead
    const next = { uri: new fake.Uri('inmemory', 'model', '/4') }
    editor.model = next
    editor.modelListeners.forEach((l) => l())
    expect(bindingOf(model)).toBeUndefined()
    expect(bindingOf(next)).toEqual({ sha: CODE_MOCK_SHA, path: SERVICE_PATH })
    detach()
    expect(bindingOf(next)).toBeUndefined()
  })

  it('does nothing at a position that is not code at a commit', () => {
    const editor = new FakeEditor({ uri: new fake.Uri('inmemory', 'model', '/9') })
    const { handlers } = attach(editor)
    editor.run('skeptic.findCallers')
    expect(handlers.onAction).not.toHaveBeenCalled()
  })

  it('opens a jump to another file through the host', () => {
    const editor = new FakeEditor(codeModel(RESOLVER_PATH))
    const { handlers, detach } = attach(editor)
    const opener = fake.state.opener!
    const target = codeModel(SERVICE_PATH).uri
    const range = { startLineNumber: 15, startColumn: 21, endLineNumber: 15, endColumn: 29 }
    expect(opener.openCodeEditor(editor, target, range)).toBe(true)
    expect(handlers.onNavigate).toHaveBeenCalledWith({
      sha: CODE_MOCK_SHA,
      path: SERVICE_PATH,
      line: 15,
      column: 21,
    })
    expect(opener.openCodeEditor(editor, target, { lineNumber: 4, column: 2 })).toBe(true)
    expect(handlers.onNavigate).toHaveBeenLastCalledWith({
      sha: CODE_MOCK_SHA,
      path: SERVICE_PATH,
      line: 4,
      column: 2,
    })
    // A peek's own embedded editor is not attached: the last focused editor takes the jump
    expect(opener.openCodeEditor({ getId: () => 'peek' }, target)).toBe(true)
    expect(handlers.onNavigate).toHaveBeenLastCalledWith({ sha: CODE_MOCK_SHA, path: SERVICE_PATH })
    // Not code at a commit: Monaco handles it
    expect(opener.openCodeEditor(editor, new fake.Uri('inmemory', 'model', '/1'))).toBe(false)
    detach()
    expect(opener.openCodeEditor(editor, target, range)).toBe(false)
  })

  it('follows only the user moving the cursor', () => {
    const editor = new FakeEditor(codeModel(RESOLVER_PATH))
    const { handlers } = attach(editor)
    editor.cursorListeners.forEach((l) => l({ source: 'api' }))
    expect(handlers.onCursor).not.toHaveBeenCalled()
    editor.cursorListeners.forEach((l) => l({ source: 'mouse' }))
    editor.cursorListeners.forEach((l) => l({ source: 'keyboard' }))
    expect(handlers.onCursor).toHaveBeenCalledTimes(2)
    expect(handlers.onCursor).toHaveBeenCalledWith({
      sha: CODE_MOCK_SHA,
      path: RESOLVER_PATH,
      line: 14,
      column: 20,
    })
  })
})

describe('ensureModel', () => {
  it('loads a file into its own model once', async () => {
    let fetched = 0
    server.use(
      http.get('/api/code/:sha/file', ({ params }) => {
        fetched++
        return HttpResponse.json({
          commit: params.sha,
          path: SERVICE_PATH,
          binary: false,
          content: 'public class ExperimentService {}',
        })
      }),
    )
    expect(await ensureModel(CODE_MOCK_SHA, SERVICE_PATH)).toBe(true)
    const once = fetched
    expect(once).toBeGreaterThan(0)
    expect(await ensureModel(CODE_MOCK_SHA, SERVICE_PATH)).toBe(true)
    // The second call finds the model and asks the app nothing
    expect(fetched).toBe(once)
    expect(fake.models.size).toBe(1)
    const model = fake.models.get(`skeptic-code://${CODE_MOCK_SHA}/${SERVICE_PATH}`)!
    expect(model.language).toBe('java')
    expect(model.value).toContain('public class ExperimentService')
  })

  it('creates no model for a binary file and fails for a missing one', async () => {
    server.use(
      http.get('/api/code/:sha/file', ({ params }) =>
        HttpResponse.json({ commit: params.sha, path: 'a.png', binary: true }),
      ),
    )
    expect(await ensureModel(CODE_MOCK_SHA, 'a.png')).toBe(false)
    expect(fake.models.size).toBe(0)
    server.resetHandlers()
    await expect(ensureModel(CODE_MOCK_SHA, 'no/such.java')).rejects.toMatchObject({ status: 404 })
  })
})

describe('attachDiffNavigation', () => {
  const BASE = 'ba5e000000000000000000000000000000000001'
  const diffEditor = (modified: FakeEditor, original: FakeEditor) =>
    ({
      getModifiedEditor: () => modified,
      getOriginalEditor: () => original,
    }) as unknown as Parameters<typeof attachDiffNavigation>[0]

  it('binds the head to the modified side and the merge-base to the original', () => {
    const modified = new FakeEditor({ uri: new fake.Uri('inmemory', 'model', '/m') })
    const original = new FakeEditor({ uri: new fake.Uri('inmemory', 'model', '/o') })
    const detach = attachDiffNavigation(diffEditor(modified, original), {
      head: CODE_MOCK_SHA,
      mergeBase: BASE,
      path: SERVICE_PATH,
      basePath: 'old/Path.java',
      onNavigate: vi.fn(),
    })
    expect(bindingOf(modified.model!)).toEqual({ sha: CODE_MOCK_SHA, path: SERVICE_PATH })
    expect(bindingOf(original.model!)).toEqual({ sha: BASE, path: 'old/Path.java' })
    // No panel to show them in, so no panel actions
    expect(modified.actions.has('skeptic.findCallers')).toBe(false)
    detach()
    expect(bindingOf(modified.model!)).toBeUndefined()
    expect(bindingOf(original.model!)).toBeUndefined()
  })

  it('leaves the original side alone without a merge-base', () => {
    const modified = new FakeEditor({ uri: new fake.Uri('inmemory', 'model', '/m2') })
    const original = new FakeEditor({ uri: new fake.Uri('inmemory', 'model', '/o2') })
    attachDiffNavigation(diffEditor(modified, original), {
      head: CODE_MOCK_SHA,
      path: SERVICE_PATH,
      onNavigate: vi.fn(),
      onAction: vi.fn(),
    })
    expect(bindingOf(original.model!)).toBeUndefined()
    expect(original.actions.size).toBe(0)
    expect(modified.actions.has('skeptic.findCallers')).toBe(true)
  })
})
