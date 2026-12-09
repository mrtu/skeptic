import { render } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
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
  const editor = { getModel: () => model, setPosition: vi.fn(), revealLineInCenter: vi.fn() }
  return { uri, editor }
})

vi.mock('@monaco-editor/react', async () => {
  const { useEffect } = await import('react')
  return {
    Editor: ({ onMount }: { onMount: (editor: unknown) => void }) => {
      // Mounted once, as Monaco does
      useEffect(() => onMount(fake.editor), [])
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
