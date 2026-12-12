import { screen, waitFor, within } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import {
  DIFF_MOCK_BASE,
  DIFF_MOCK_HEAD,
  DIFF_MOCK_PR,
  diffHandlers,
  diffMockFile,
  diffMockFindings,
  diffMockHints,
  diffMockThreads,
} from '../../../mocks/diff'
import { ANNOTATION_MOCK_ITEMS } from '../../../mocks/annotations'
import { annotationsByPath, annotationsOfFile, DEFAULT_FILTER } from '../../annotations'
import { placeZones } from '../model/zones'
import { renderWithQueries } from '../testing'
import type { DiffMode } from '../types'
import FocusedDiff from './FocusedDiff'
import { DiffActionsContext, type DiffActions } from './DiffActions'

interface FakeZone {
  afterLineNumber: number
  heightInPx: number
  domNode: HTMLElement
  showInHiddenAreas?: boolean
}

/** Records the view zones the component adds to each side of the diff editor. */
class FakeCodeEditor {
  zones = new Map<string, FakeZone>()
  layouts: string[] = []
  private next = 0
  focused = false
  /** The decorations of each collection created, cleared ones emptied. */
  decorations: { options: Record<string, unknown>; range: { startLineNumber: number } }[][] = []
  hasTextFocus() {
    return this.focused
  }
  createDecorationsCollection(list: FakeCodeEditor['decorations'][number]) {
    const kept = [...list]
    this.decorations.push(kept)
    return { clear: () => kept.splice(0) }
  }
  glyphs() {
    return this.decorations.flat().filter((d) => d.options.glyphMarginClassName)
  }
  changeViewZones(callback: (accessor: unknown) => void) {
    callback({
      addZone: (zone: FakeZone) => {
        const id = `z${this.next++}`
        this.zones.set(id, zone)
        return id
      },
      removeZone: (id: string) => this.zones.delete(id),
      layoutZone: (id: string) => this.layouts.push(id),
    })
  }
}

const editors = vi.hoisted(() => ({
  original: undefined as unknown,
  modified: undefined as unknown,
  props: undefined as Record<string, unknown> | undefined,
}))

// The navigation the code feature adds to the diff editor (UI-4), recorded rather than run
const navigation = vi.hoisted(() => ({
  calls: [] as { editor: unknown; options: Record<string, unknown> }[],
  detached: 0,
}))
vi.mock('../../code/monaco/diff', () => ({
  attachDiffNavigation: (editor: unknown, options: Record<string, unknown>) => {
    navigation.calls.push({ editor, options })
    return () => (navigation.detached += 1)
  },
}))

// Monaco itself cannot load in happy-dom
vi.mock('../../../monaco/setup', () => ({}))

vi.mock('@monaco-editor/react', async () => {
  const { useEffect } = await import('react')
  return {
    DiffEditor: (props: Record<string, unknown> & { onMount: (editor: unknown) => void }) => {
      editors.props = props
      useEffect(() => {
        props.onMount({
          getOriginalEditor: () => editors.original,
          getModifiedEditor: () => editors.modified,
        })
        // Monaco calls onMount once
      }, [])
      return <div data-testid="monaco" />
    },
  }
})

/** Resize callbacks run only when the test says so. */
class ManualResizeObserver {
  static callbacks: (() => void)[] = []
  constructor(callback: () => void) {
    ManualResizeObserver.callbacks.push(callback)
  }
  observe() {}
  disconnect() {}
}

const server = setupServer(...diffHandlers)
beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
beforeEach(() => {
  editors.original = new FakeCodeEditor()
  editors.modified = new FakeCodeEditor()
  navigation.calls = []
  navigation.detached = 0
  ManualResizeObserver.callbacks = []
  vi.stubGlobal('ResizeObserver', ManualResizeObserver)
})
afterEach(() => {
  server.resetHandlers()
  vi.unstubAllGlobals()
})
afterAll(() => server.close())

/** The annotations of the kind mocks' findings, hints and threads: the zones these tests count. */
const owners = new Set([
  ...diffMockFindings.map((f) => f.key),
  ...diffMockHints.map((h) => h.id),
  ...diffMockThreads.map((t) => t.id),
])
const KIND_MOCKS = ANNOTATION_MOCK_ITEMS.filter(
  (a) => ['finding', 'hint', 'github-thread'].includes(a.kind) && owners.has(a.owner.id),
)

const original = () => editors.original as FakeCodeEditor
const modified = () => editors.modified as FakeCodeEditor

function renderFile(index: number, mode: DiffMode = 'split') {
  const { diff } = diffMockFile(index)
  const zones = placeZones(
    diff.hunks,
    annotationsOfFile(annotationsByPath(KIND_MOCKS, DEFAULT_FILTER), diff.path, diff.basePath),
  )
  return renderWithQueries(
    <FocusedDiff
      pr={DIFF_MOCK_PR}
      head={DIFF_MOCK_HEAD}
      mergeBase={DIFF_MOCK_BASE}
      diff={diff}
      zones={zones}
      mode={mode}
    />,
  )
}

describe('FocusedDiff', () => {
  it('loads both full files into the diff editor', async () => {
    renderFile(0)
    await screen.findByTestId('monaco')
    const file = diffMockFile(0)
    expect(editors.props?.original).toBe(file.base!.join('\n'))
    expect(editors.props?.modified).toBe(file.head!.join('\n'))
    expect(editors.props?.language).toBe('java')
    expect(editors.props?.options).toMatchObject({
      readOnly: true,
      renderSideBySide: true,
      hideUnchangedRegions: { enabled: true },
    })
  })

  it('adds a view zone under the anchored line and fills it through React', async () => {
    renderFile(0)
    await waitFor(() => expect(modified().zones.size).toBeGreaterThan(0))
    const blocker = diffMockFindings[0]
    const zone = [...modified().zones.values()].find(
      (z) => z.afterLineNumber === blocker.anchors[0].lines.end,
    )!
    await waitFor(() =>
      expect(within(zone.domNode).getByRole('button', { name: blocker.title })).toBeTruthy(),
    )
    expect(within(zone.domNode).getByText('Hint · Risk')).toBeTruthy()
    expect(original().zones.size).toBe(0)
  })

  it('puts base anchors in the original editor in split view', async () => {
    renderFile(2, 'split')
    await waitFor(() => expect(original().zones.size).toBe(1))
    const [zone] = original().zones.values()
    expect(zone.afterLineNumber).toBe(diffMockFindings[2].anchors[0].lines.end)
  })

  it('moves base anchors to the modified editor in unified view', async () => {
    renderFile(2, 'unified')
    await waitFor(() => expect(modified().zones.size).toBe(1))
    expect(original().zones.size).toBe(0)
    expect(editors.props?.options).toMatchObject({ renderSideBySide: false })
  })

  it('resizes a zone to its content', async () => {
    renderFile(39)
    await waitFor(() => expect(modified().zones.size).toBe(1))
    const [[id, zone]] = modified().zones.entries()
    expect(zone.heightInPx).toBe(48)
    // happy-dom has no layout, so the content measures 0 and the zone keeps only its padding
    ManualResizeObserver.callbacks.forEach((callback) => callback())
    expect(zone.heightInPx).toBe(8)
    expect(modified().layouts).toEqual([id])
    // An unchanged height does not lay the zone out again
    ManualResizeObserver.callbacks.forEach((callback) => callback())
    expect(modified().layouts).toEqual([id])
  })

  it('marks each annotated line in the glyph margin, its hover escaped text (REF-3)', async () => {
    renderFile(0)
    await waitFor(() => expect(modified().glyphs().length).toBeGreaterThan(0))
    expect(editors.props?.options).toMatchObject({ glyphMargin: true })
    const blocker = diffMockFindings[0]
    const glyph = modified()
      .glyphs()
      .find((d) => d.range.startLineNumber === blocker.anchors[0].lines.end)!
    expect(glyph.options.glyphMarginClassName).toBe('ann-glyph sk-tone-danger')
    const hover = glyph.options.glyphMarginHoverMessage as Record<string, unknown>
    expect(hover).toMatchObject({ isTrusted: false, supportHtml: false })
    expect(String(hover.value)).toContain('Finding, Hint')
  })

  it('shows its zones in hidden unchanged regions, so a finding far from a change has a place (F31-1)', async () => {
    renderFile(0)
    await waitFor(() => expect(modified().zones.size).toBeGreaterThan(0))
    for (const zone of modified().zones.values()) expect(zone.showInHiddenAreas).toBe(true)
  })

  it('removes its zones when it unmounts', async () => {
    const { unmount } = renderFile(0)
    await waitFor(() => expect(modified().zones.size).toBeGreaterThan(0))
    unmount()
    expect(modified().zones.size).toBe(0)
  })

  it('rebuilds the sides from the hunks when the files are not available', async () => {
    server.use(http.get('/api/code/:sha/file', () => new HttpResponse(null, { status: 404 })))
    renderFile(1)
    await screen.findByTestId('monaco')
    expect(screen.getByText(/Only the changed lines are available/)).toBeInTheDocument()
    const modifiedLines = String(editors.props?.modified).split('\n')
    const added = diffMockFile(1).diff.hunks[0].lines.find((l) => l.kind === 'ADDED')!
    expect(modifiedLines[added.headLine! - 1]).toBe(added.text)
    expect(modifiedLines[0]).toBe('')
  })

  it('uses an empty original for an added file without asking for it', async () => {
    const requested: string[] = []
    server.events.on('request:start', ({ request }) => {
      requested.push(new URL(request.url).pathname)
    })
    renderFile(7)
    await screen.findByTestId('monaco')
    expect(editors.props?.original).toBe('')
    expect(editors.props?.modified).toBe(diffMockFile(7).head!.join('\n'))
    expect(requested.every((path) => path === `/api/code/${DIFF_MOCK_HEAD}/file`)).toBe(true)
    server.events.removeAllListeners()
  })

  it('reads the base of a renamed file at its old path', async () => {
    renderFile(21)
    await screen.findByTestId('monaco')
    expect(editors.props?.original).toBe(diffMockFile(21).base!.join('\n'))
  })
})

function renderWithActions(index: number, actions: Partial<DiffActions>) {
  const { diff } = diffMockFile(index)
  const zones = placeZones(diff.hunks, [])
  return renderWithQueries(
    <DiffActionsContext.Provider value={{ openFinding: () => {}, ...actions }}>
      <FocusedDiff
        pr={DIFF_MOCK_PR}
        head={DIFF_MOCK_HEAD}
        mergeBase={DIFF_MOCK_BASE}
        diff={diff}
        zones={zones}
        mode="split"
      />
    </DiffActionsContext.Provider>,
  )
}

describe('FocusedDiff code navigation', () => {
  it('attaches navigation on mount, at the head and the merge-base, and detaches on unmount', async () => {
    const { unmount } = renderWithActions(21, {})
    await waitFor(() => expect(navigation.calls).toHaveLength(1))
    const { options } = navigation.calls[0]
    const file = diffMockFile(21).diff
    expect(options).toMatchObject({
      head: DIFF_MOCK_HEAD,
      mergeBase: DIFF_MOCK_BASE,
      path: file.path,
      basePath: file.basePath,
    })
    unmount()
    expect(navigation.detached).toBe(1)
  })

  it('takes a jump to the code screen through the workspace', async () => {
    const went: unknown[] = []
    renderWithActions(0, { navigateCode: (location) => went.push(location) })
    await waitFor(() => expect(navigation.calls).toHaveLength(1))
    const onNavigate = navigation.calls[0].options.onNavigate as (l: unknown) => void
    const target = { sha: DIFF_MOCK_HEAD, path: 'a/B.java', line: 12, column: 3 }
    onNavigate(target)
    expect(went).toEqual([target])
  })

  it('adds a finding on the side the user is in', async () => {
    const added: unknown[] = []
    renderWithActions(21, { addFinding: (selection) => added.push(selection) })
    await waitFor(() => expect(navigation.calls).toHaveLength(1))
    const onAddFinding = navigation.calls[0].options.onAddFinding as (l: {
      start: number
      end: number
    }) => void
    onAddFinding({ start: 3, end: 5 })
    ;(editors.original as FakeCodeEditor).focused = true
    onAddFinding({ start: 7, end: 7 })
    const file = diffMockFile(21).diff
    expect(added).toEqual([
      { path: file.path, side: 'HEAD', lines: { start: 3, end: 5 }, head: DIFF_MOCK_HEAD },
      { path: file.basePath, side: 'BASE', lines: { start: 7, end: 7 }, head: DIFF_MOCK_HEAD },
    ])
  })

  it('offers no add when the workspace takes no finding, and shows symbols in the panel', async () => {
    const shown: unknown[] = []
    renderWithActions(0, { showSymbol: (action, position) => shown.push([action, position]) })
    await waitFor(() => expect(navigation.calls).toHaveLength(1))
    const { options } = navigation.calls[0]
    expect(options.onAddFinding).toBeUndefined()
    const position = { sha: DIFF_MOCK_HEAD, path: 'a/B.java', line: 1, column: 1 }
    ;(options.onAction as (a: string, p: unknown) => void)('callers', position)
    expect(shown).toEqual([['callers', position]])
  })

  it('hands a cursor move to the workspace to follow, not to the panel at once (UI4-4)', async () => {
    const shown: unknown[] = []
    const followed: unknown[] = []
    renderWithActions(0, {
      showSymbol: (action, position) => shown.push([action, position]),
      followCursor: (position) => followed.push(position),
    })
    await waitFor(() => expect(navigation.calls).toHaveLength(1))
    const position = { sha: DIFF_MOCK_HEAD, path: 'a/B.java', line: 4, column: 2 }
    ;(navigation.calls[0].options.onCursor as (p: unknown) => void)(position)
    expect(followed).toEqual([position])
    expect(shown).toEqual([])
  })
})
