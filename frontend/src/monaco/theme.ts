import type * as Monaco from 'monaco-editor'
import { COLOURS, type Theme } from '../styles/tokens'
import { currentTheme, onThemeChange } from '../ui/theme'

/** Monaco's names for the app's two themes (UX §1.3). */
export const MONACO_THEMES: Record<Theme, string> = {
  light: 'skeptic-light',
  dark: 'skeptic-dark',
}

/** The theme data, from the same values as `tokens.css`. */
export function monacoThemeData(theme: Theme): Monaco.editor.IStandaloneThemeData {
  const c = COLOURS[theme]
  return {
    base: theme === 'dark' ? 'vs-dark' : 'vs',
    inherit: true,
    rules: [],
    colors: {
      'editor.background': c.bg,
      'editor.foreground': c.fg,
      'editorLineNumber.foreground': c['fg-muted'],
      'editorLineNumber.activeForeground': c.fg,
      'editor.lineHighlightBackground': c['bg-subtle'],
      'editor.lineHighlightBorder': c['bg-subtle'],
      'editor.selectionBackground': c['accent-subtle'],
      'editor.inactiveSelectionBackground': c['bg-inset'],
      'editorCursor.foreground': c.accent,
      'editorGutter.background': c.bg,
      'editorIndentGuide.background1': c['border-muted'],
      'editorWhitespace.foreground': c['border-muted'],
      'editorLink.activeForeground': c.accent,
      'editorWidget.background': c['overlay-bg'],
      'editorWidget.foreground': c.fg,
      'editorWidget.border': c.border,
      'editorHoverWidget.background': c['overlay-bg'],
      'editorHoverWidget.border': c.border,
      'editorSuggestWidget.background': c['overlay-bg'],
      'editorSuggestWidget.border': c.border,
      'peekView.border': c.accent,
      'peekViewEditor.background': c['bg-subtle'],
      'peekViewResult.background': c['bg-subtle'],
      'peekViewTitle.background': c['bg-subtle'],
      'menu.background': c['overlay-bg'],
      'menu.foreground': c.fg,
      'menu.border': c.border,
      'menu.selectionBackground': c['bg-hover'],
      'menu.selectionForeground': c.fg,
      'menu.separatorBackground': c['border-muted'],
      focusBorder: c.focus,
      'scrollbarSlider.background': `${c.border.slice(0, 7)}80`,
      'scrollbarSlider.hoverBackground': c.border,
      'diffEditor.insertedLineBackground': c['diff-add-bg'],
      'diffEditor.insertedTextBackground': c['diff-add-num'],
      'diffEditor.removedLineBackground': c['diff-del-bg'],
      'diffEditor.removedTextBackground': c['diff-del-num'],
      'diffEditorGutter.insertedLineBackground': c['diff-add-num'],
      'diffEditorGutter.removedLineBackground': c['diff-del-num'],
      'diffEditor.border': c.border,
      'diffEditor.unchangedRegionBackground': c['bg-subtle'],
      'diffEditor.unchangedRegionForeground': c['fg-muted'],
    },
  }
}

type MonacoApi = Pick<typeof Monaco, 'editor'>

/**
 * Defines both themes, applies the app's, and follows every later switch with one global `setTheme` (Monaco's theme
 * is global, so every editor changes together). Returns the Monaco to hand to `@monaco-editor/react`'s loader: the
 * same, except that `editor.setTheme` ignores the library's own default ("light", applied on every mount) and
 * applies the app's theme instead. A `skeptic-*` name passes through.
 */
export function installMonacoThemes<M extends MonacoApi>(monaco: M): M {
  const setTheme = monaco.editor.setTheme.bind(monaco.editor)
  monaco.editor.defineTheme(MONACO_THEMES.light, monacoThemeData('light'))
  monaco.editor.defineTheme(MONACO_THEMES.dark, monacoThemeData('dark'))
  const applyAppTheme = () => setTheme(MONACO_THEMES[currentTheme()])
  applyAppTheme()
  onThemeChange(applyAppTheme)
  return {
    ...monaco,
    editor: {
      ...monaco.editor,
      setTheme: (name: string) =>
        Object.values(MONACO_THEMES).includes(name) ? setTheme(name) : applyAppTheme(),
    },
  }
}
