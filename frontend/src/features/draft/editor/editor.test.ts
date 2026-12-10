// The Markdown editor (UX §1.7, §2.1) on a real CodeMirror view: list continuation, the shortcuts through the
// keymap, and the paste rule fed clipboard events. The clipboard is read as plain text only, never as HTML
import { EditorSelection, EditorState } from '@codemirror/state'
import { EditorView, runScopeHandlers } from '@codemirror/view'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { editorExtensions, type EditorCallbacks } from './setup'
import { pastedUrl } from './commands'

const views: EditorView[] = []
afterEach(() => {
  for (const view of views.splice(0)) view.destroy()
})

/** A view with `|` as the cursor, or `«` and `»` around the selection. */
function editor(text: string, callbacks: EditorCallbacks = {}) {
  let doc = text
  let anchor: number
  let head: number
  if (doc.includes('«')) {
    anchor = doc.indexOf('«')
    doc = doc.replace('«', '')
    head = doc.indexOf('»')
    doc = doc.replace('»', '')
  } else {
    anchor = head = doc.indexOf('|') >= 0 ? doc.indexOf('|') : doc.length
    doc = doc.replace('|', '')
  }
  const parent = document.createElement('div')
  document.body.append(parent)
  const view = new EditorView({
    parent,
    state: EditorState.create({
      doc,
      selection: EditorSelection.single(anchor, head),
      extensions: editorExtensions({ label: 'Test editor', callbacks: { current: callbacks } }),
    }),
  })
  views.push(view)
  return view
}

/** The document with `|` at the cursor. */
function shown(view: EditorView): string {
  const { from, to } = view.state.selection.main
  const doc = view.state.doc.toString()
  return from === to
    ? doc.slice(0, from) + '|' + doc.slice(from)
    : doc.slice(0, from) + '«' + doc.slice(from, to) + '»' + doc.slice(to)
}

const isMac = /Mac|iPhone|iPad/.test(navigator.platform)

function press(view: EditorView, key: string, mods: { mod?: boolean; shift?: boolean } = {}) {
  const code: Record<string, number> = { '7': 55, '8': 56, '.': 190, p: 80, Enter: 13 }
  const event = new KeyboardEvent('keydown', {
    key,
    keyCode: code[key] ?? key.toUpperCase().charCodeAt(0),
    metaKey: mods.mod === true && isMac,
    ctrlKey: mods.mod === true && !isMac,
    shiftKey: mods.shift === true,
    bubbles: true,
    cancelable: true,
  })
  return runScopeHandlers(view, event, 'editor')
}

/** A paste event with the given clipboard types. */
function paste(view: EditorView, data: Record<string, string>) {
  const getData = vi.fn((type: string) => data[type] ?? '')
  const event = new Event('paste', { bubbles: true, cancelable: true }) as ClipboardEvent
  Object.defineProperty(event, 'clipboardData', { value: { getData, types: Object.keys(data) } })
  view.contentDOM.dispatchEvent(event)
  return { getData, event }
}

describe('Enter continues a list, Backspace on an empty item ends it', () => {
  it.each([
    ['- one|', '- one\n- |'],
    ['* one|', '* one\n* |'],
    ['1. one|', '1. one\n2. |'],
    ['- [ ] task|', '- [ ] task\n- [ ] |'],
    ['- [x] done|', '- [x] done\n- [ ] |'],
    ['> quoted|', '> quoted\n> |'],
  ])('%j', (before, after) => {
    const view = editor(before)
    expect(press(view, 'Enter')).toBe(true)
    expect(shown(view)).toBe(after)
  })

  it('Enter on an empty item ends the list', () => {
    const view = editor('- one\n- |')
    press(view, 'Enter')
    expect(view.state.doc.toString()).not.toContain('- one\n- \n- ')
    expect(shown(view)).toBe('- one\n|')
  })

  it('Backspace on an empty item takes its mark away', () => {
    const view = editor('- one\n- |')
    expect(press(view, 'Backspace')).toBe(true)
    expect(view.state.doc.toString()).not.toContain('- one\n- ')
  })
})

describe('shortcuts', () => {
  it.each([
    ['b', '«word»', '**«word»**'],
    ['i', '«word»', '_«word»_'],
    ['e', '«word»', '`«word»`'],
    ['b', '|', '**|**'],
  ])('⌘%s on %j', (key, before, after) => {
    const view = editor(before)
    expect(press(view, key, { mod: true })).toBe(true)
    expect(shown(view)).toBe(after)
  })

  it('⌘B again takes the marks off', () => {
    const view = editor('**«word»**')
    press(view, 'b', { mod: true })
    expect(shown(view)).toBe('«word»')
  })

  it('⌘K makes a link of the selection with url selected', () => {
    const view = editor('see «the docs» now')
    press(view, 'k', { mod: true })
    expect(shown(view)).toBe('see [the docs](«url») now')
  })

  it('⌘K on a selected URL makes it the target', () => {
    const view = editor('«https://example.com/a»')
    press(view, 'k', { mod: true })
    expect(shown(view)).toBe('[|](https://example.com/a)')
  })

  it('⌘E over lines makes a fenced block', () => {
    const view = editor('«a\nb»')
    press(view, 'e', { mod: true })
    expect(view.state.doc.toString()).toBe('```\na\nb\n```')
  })

  it.each([
    ['8', 'a\nb', '- a\n- b'],
    ['7', 'a\nb', '1. a\n2. b'],
    ['.', 'a\nb', '> a\n> b'],
    ['8', '- a\n- b', 'a\nb'],
    ['7', '- a\n- b', '1. a\n2. b'],
  ])('⌘⇧%s on %j', (key, before, after) => {
    const view = editor(before)
    view.dispatch({ selection: EditorSelection.single(0, view.state.doc.length) })
    expect(press(view, key, { mod: true, shift: true })).toBe(true)
    expect(view.state.doc.toString()).toBe(after)
  })

  it('⌘Enter saves and ⌘⇧P toggles the preview, through the latest handlers', () => {
    const onSave = vi.fn()
    const onTogglePreview = vi.fn()
    const view = editor('text|', { onSave, onTogglePreview })
    expect(press(view, 'Enter', { mod: true })).toBe(true)
    expect(onSave).toHaveBeenCalledTimes(1)
    expect(view.state.doc.toString()).toBe('text')
    expect(press(view, 'p', { mod: true, shift: true })).toBe(true)
    expect(onTogglePreview).toHaveBeenCalledTimes(1)
  })

  it('undo takes a shortcut back in one step', () => {
    const view = editor('«word»')
    press(view, 'b', { mod: true })
    press(view, 'z', { mod: true })
    expect(view.state.doc.toString()).toBe('word')
  })

  it('reports every change', () => {
    const onChange = vi.fn()
    const view = editor('a|', { onChange })
    press(view, 'b', { mod: true })
    expect(onChange).toHaveBeenLastCalledWith('a****')
  })
})

describe('paste', () => {
  it('a URL over a selection becomes a link', () => {
    const view = editor('see «the docs» now')
    paste(view, { 'text/plain': 'https://example.com/docs?a=(1)' })
    expect(shown(view)).toBe('see [the docs](https://example.com/docs?a=%281%29)| now')
  })

  it('brackets in the selection are escaped', () => {
    const view = editor('«a [b] c»')
    paste(view, { 'text/plain': 'https://example.com' })
    expect(view.state.doc.toString()).toBe('[a \\[b\\] c](https://example.com/)')
  })

  it('a URL with no selection is pasted as text', () => {
    const view = editor('see |')
    paste(view, { 'text/plain': 'https://example.com' })
    expect(shown(view)).toBe('see https://example.com|')
  })

  it.each(['javascript:alert(1)', 'JAVASCRIPT:alert(1)', 'data:text/html,<b>x</b>', 'vbscript:x'])(
    '%j over a selection is never a link',
    (url) => {
      const view = editor('«click»')
      paste(view, { 'text/plain': url })
      expect(view.state.doc.toString()).toBe(url)
    },
  )

  it('a relative path or text with spaces is no URL', () => {
    expect(pastedUrl('/admin')).toBeUndefined()
    expect(pastedUrl('docs/readme.md')).toBeUndefined()
    expect(pastedUrl('https://a.com b')).toBeUndefined()
    expect(pastedUrl(' https://a.com/x ')).toBe('https://a.com/x')
    expect(pastedUrl('mailto:a@b.com')).toBe('mailto:a@b.com')
  })

  it('reads only text/plain: HTML on the clipboard is never read or inserted', () => {
    const view = editor('|')
    const { getData, event } = paste(view, {
      'text/html': '<img src=x onerror="window.__pasteXss=1"><b>bold</b>',
      'text/plain': 'bold',
    })
    expect(getData.mock.calls.map(([type]) => type)).toEqual(['text/plain'])
    expect(view.state.doc.toString()).toBe('bold')
    expect(event.defaultPrevented).toBe(true)
    expect(view.dom.querySelector('img, b')).toBeNull()
  })

  it('HTML only, with no plain text, pastes nothing', () => {
    const view = editor('a|')
    paste(view, { 'text/html': '<script>window.__pasteXss=1</script>' })
    expect(view.state.doc.toString()).toBe('a')
    expect((window as { __pasteXss?: number }).__pasteXss).toBeUndefined()
  })

  it('HTML pasted as plain text stays text in the document, never an element', () => {
    const view = editor('|')
    paste(view, { 'text/plain': '<img src=x onerror="window.__pasteXss=1">' })
    expect(view.state.doc.toString()).toBe('<img src=x onerror="window.__pasteXss=1">')
    expect(view.dom.querySelector('img')).toBeNull()
  })
})

describe('the editor', () => {
  it('has an accessible label and shows bidi controls instead of applying them', () => {
    const view = editor('a\u202Eb|')
    expect(view.contentDOM.getAttribute('aria-label')).toBe('Test editor')
    expect(view.contentDOM.getAttribute('aria-multiline')).toBe('true')
    expect(view.dom.querySelector('.cm-specialChar')).not.toBeNull()
  })

  // Wave UXb review, U10-2: every invisible character the check flags is shown, an emoji's own are not
  it.each([
    ['tag characters', 'a\u{E0068}\u{E0069}b|', 2],
    ['a variation selector after a letter', 'a\uFE0Fb|', 1],
    ['U+206A', 'a\u206Ab|', 1],
    ['the Hangul filler', 'a\u3164b|', 1],
    ['a zero-width joiner between letters', 'a\u200Db|', 1],
  ])('shows %s', (_, text, count) => {
    const view = editor(text)
    expect(view.dom.querySelectorAll('.cm-specialChar').length).toBe(count)
  })

  it('leaves an emoji’s selector and joiner alone', () => {
    const view = editor('⚠️ 👩‍💻|')
    expect(view.dom.querySelector('.cm-specialChar')).toBeNull()
  })
})
