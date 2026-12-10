import { describe, expect, it, vi } from 'vitest'
import { COLOURS } from '../styles/tokens'
import { setThemeChoice } from '../ui/theme'
import { installMonacoThemes, MONACO_THEMES, monacoThemeData } from './theme'

function fakeMonaco() {
  const editor = {
    defineTheme: vi.fn(),
    setTheme: vi.fn(),
    create: vi.fn(),
  }
  return { editor, languages: {} }
}

describe('Monaco themes', () => {
  it('take their colours from the tokens', () => {
    const dark = monacoThemeData('dark')
    expect(dark.base).toBe('vs-dark')
    expect(dark.colors['editor.background']).toBe(COLOURS.dark.bg)
    expect(dark.colors['diffEditor.insertedLineBackground']).toBe(COLOURS.dark['diff-add-bg'])
    expect(dark.colors['diffEditor.removedLineBackground']).toBe(COLOURS.dark['diff-del-bg'])
    const light = monacoThemeData('light')
    expect(light.base).toBe('vs')
    expect(light.colors['editor.background']).toBe(COLOURS.light.bg)
    // Monaco takes #RRGGBB or #RRGGBBAA only
    for (const value of [...Object.values(dark.colors), ...Object.values(light.colors)]) {
      expect(value).toMatch(/^#[0-9a-f]{6}([0-9a-f]{2})?$/)
    }
  })

  it('define both, apply the app theme, and switch with it globally', () => {
    setThemeChoice('light')
    const monaco = fakeMonaco()
    const configured = installMonacoThemes(monaco as never) as unknown as ReturnType<
      typeof fakeMonaco
    >
    expect(monaco.editor.defineTheme).toHaveBeenCalledWith('skeptic-light', expect.anything())
    expect(monaco.editor.defineTheme).toHaveBeenCalledWith('skeptic-dark', expect.anything())
    expect(monaco.editor.setTheme).toHaveBeenLastCalledWith(MONACO_THEMES.light)
    setThemeChoice('dark')
    expect(monaco.editor.setTheme).toHaveBeenLastCalledWith(MONACO_THEMES.dark)
    // The editor wrapper asks for "light" on every mount: the app's theme applies instead
    configured.editor.setTheme('light')
    expect(monaco.editor.setTheme).toHaveBeenLastCalledWith(MONACO_THEMES.dark)
    configured.editor.setTheme('skeptic-light')
    expect(monaco.editor.setTheme).toHaveBeenLastCalledWith(MONACO_THEMES.light)
    // The rest of the API is the same
    expect(configured.editor.create).toBe(monaco.editor.create)
    expect(configured.languages).toBe(monaco.languages)
    setThemeChoice('system')
  })
})
