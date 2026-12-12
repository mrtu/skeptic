import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { cleanup, render } from '@testing-library/react'
import { useState } from 'react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { HOSTILE_TITLE as HOSTILE } from '../../../mocks/annotations'
import { annotation, linesTarget, symbolTarget } from '../../annotations/testing'
import { TooltipProvider } from '../../../ui'
import type { CodeEditorProps } from './CodeEditor'

const SHA = 'c0de000000000000000000000000000000000001'
const PATH = 'a/B.java'

/** A stand-in for the Monaco editor the component reveals lines in: Monaco cannot load in happy-dom. */
const fake = vi.hoisted(() => {
  const uri = (sha: string, path: string) => ({ toString: () => `skeptic-code://${sha}/${path}` })
  const model = {
    uri: uri('c0de000000000000000000000000000000000001', 'a/B.java'),
    getLineCount: () => 40,
  }
  /** View zones as Monaco holds them: added, laid out and removed through `changeViewZones`. */
  const zones = new Map<string, { afterLineNumber: number; domNode: HTMLElement }>()
  let next = 0
  const decorations: { options: Record<string, unknown>; range: { startLineNumber: number } }[][] =
    []
  const editor = {
    getModel: () => model,
    setPosition: vi.fn(),
    revealLineInCenter: vi.fn(),
    updateOptions: vi.fn(),
    changeViewZones: (
      change: (accessor: {
        addZone: (zone: { afterLineNumber: number; domNode: HTMLElement }) => string
        removeZone: (id: string) => void
        layoutZone: (id: string) => void
      }) => void,
    ) =>
      change({
        addZone: (zone) => {
          const id = `zone-${++next}`
          zones.set(id, zone)
          return id
        },
        removeZone: (id) => void zones.delete(id),
        layoutZone: () => {},
      }),
    createDecorationsCollection: (list: (typeof decorations)[number]) => {
      decorations.push(list)
      return { clear: () => decorations.splice(decorations.indexOf(list), 1) }
    },
  }
  return { uri, editor, zones, decorations }
})

vi.mock('@monaco-editor/react', async () => {
  const { useEffect } = await import('react')
  return {
    Editor: ({
      onMount,
      options,
    }: {
      onMount: (editor: unknown) => void
      options: { glyphMargin?: boolean }
    }) => {
      // Mounted once, as Monaco does
      useEffect(() => onMount(fake.editor), [])
      // The options as the wrapper applies them on every render
      fake.editor.updateOptions(options)
      return <div data-testid="monaco" />
    },
  }
})
vi.mock('../monaco/navigation', () => ({
  attachCodeNavigation: () => () => {},
  codeUri: fake.uri,
}))

const { default: CodeEditor } = await import('./CodeEditor')

function props(overrides: Partial<CodeEditorProps> = {}): CodeEditorProps {
  return {
    sha: SHA,
    path: PATH,
    content: 'class B {}',
    line: 30,
    column: 5,
    onNavigate: vi.fn(),
    ...overrides,
  }
}

describe('CodeEditor', () => {
  it('reveals the line on every navigation, even to the place it already shows (UI4-3)', () => {
    const view = render(<CodeEditor {...props({ reveal: 0 })} />)
    expect(fake.editor.revealLineInCenter).toHaveBeenCalledTimes(1)
    expect(fake.editor.setPosition).toHaveBeenLastCalledWith({ lineNumber: 30, column: 5 }, 'api')

    // F12 to the declaration the URL already names: same line and column, a new navigation
    view.rerender(<CodeEditor {...props({ reveal: 1 })} />)
    expect(fake.editor.revealLineInCenter).toHaveBeenCalledTimes(2)
    expect(fake.editor.revealLineInCenter).toHaveBeenLastCalledWith(30)

    // A render for any other reason moves nothing
    view.rerender(<CodeEditor {...props({ reveal: 1 })} />)
    expect(fake.editor.revealLineInCenter).toHaveBeenCalledTimes(2)
  })
})

function Providers({ children }: { children: React.ReactNode }) {
  const [client] = useState(() => new QueryClient())
  return (
    <QueryClientProvider client={client}>
      <TooltipProvider>{children}</TooltipProvider>
    </QueryClientProvider>
  )
}
const show = (ui: React.ReactElement) => render(ui, { wrapper: Providers })

describe('CodeEditor annotations (REF-5)', () => {
  const note = annotation({
    kind: 'graph-note',
    id: 'n1',
    targets: [symbolTarget('a.B#c()', { path: PATH, start: 3, end: 7 })],
    title: HOSTILE,
  })
  const signal = annotation({
    kind: 'signal',
    id: 's1',
    targets: [linesTarget(PATH, 'HEAD', 12)],
    title: 'catch-all *here*',
    tone: 'attention',
  })
  const item = (a: typeof note, surface: 'zone' | 'gutter') => ({
    id: `${a.id}:0`,
    annotation: a,
    target: 0,
    surface,
  })

  afterEach(() => {
    cleanup()
    fake.zones.clear()
    fake.decorations.length = 0
  })

  it("puts each line's zones under it, drawn by the kind's renderer, the text as text", () => {
    show(
      <CodeEditor
        {...props({
          zones: [{ line: 7, items: [item(note, 'zone')] }],
          marks: [{ line: 7, items: [item(note, 'zone')] }],
        })}
      />,
    )
    const zones = [...fake.zones.values()]
    expect(zones.map((z) => z.afterLineNumber)).toEqual([7])
    const zone = zones[0]!.domNode
    expect(zone.querySelector('[data-annotation="graph-note:n1"]')).not.toBeNull()
    expect(zone.textContent).toContain('<img src=x onerror=')
    expect(zone.querySelector('img')).toBeNull()
  })

  it('clamps a zone past the end of the file to its last line, and removes zones it no longer has', () => {
    const view = show(
      <CodeEditor {...props({ zones: [{ line: 400, items: [item(note, 'zone')] }] })} />,
    )
    expect([...fake.zones.values()].map((z) => z.afterLineNumber)).toEqual([40])
    view.rerender(<CodeEditor {...props({ zones: [] })} />)
    expect(fake.zones.size).toBe(0)
  })

  it('marks each line in the gutter in its strongest tone, its titles escaped in the hover', () => {
    show(
      <CodeEditor
        {...props({
          marks: [
            { line: 7, items: [item(note, 'zone')] },
            { line: 12, items: [item(signal, 'gutter')] },
          ],
        })}
      />,
    )
    expect(fake.editor.updateOptions).toHaveBeenLastCalledWith(
      expect.objectContaining({ glyphMargin: true }),
    )
    const [list] = fake.decorations
    expect(list!.map((d) => d.range.startLineNumber)).toEqual([7, 12])
    expect(list![1]!.options.glyphMarginClassName).toBe('ann-glyph sk-tone-attention')
    const hover = list![1]!.options.glyphMarginHoverMessage as Record<string, unknown>
    expect(hover).toMatchObject({ isTrusted: false, supportHtml: false })
    expect(hover.value).toBe('1 annotation\\: Signal\n\ncatch\\-all \\*here\\*')
  })

  it('shows no glyph margin for a file with no marks', () => {
    show(<CodeEditor {...props()} />)
    expect(fake.editor.updateOptions).toHaveBeenLastCalledWith(
      expect.objectContaining({ glyphMargin: false }),
    )
    expect(fake.decorations).toEqual([])
  })
})
