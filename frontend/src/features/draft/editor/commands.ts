import { EditorSelection, type ChangeSpec, type EditorState } from '@codemirror/state'
import type { Command } from '@codemirror/view'
import { safeLinkHref } from '../../review/markdown/SafeMarkdown'

/**
 * The Markdown editor's commands (UX §1.7): emphasis, links, code, lists and quotes, and paste-to-link. Each works on
 * every selection range and is one undo step.
 */

/** Wraps each range in `open`/`close`, or takes them off when the range is already wrapped. */
export function wrap(open: string, close = open): Command {
  return ({ state, dispatch }) => {
    const changes = state.changeByRange((range) => {
      const before = state.sliceDoc(range.from - open.length, range.from)
      const after = state.sliceDoc(range.to, range.to + close.length)
      if (!range.empty && before === open && after === close) {
        return {
          changes: [
            { from: range.from - open.length, to: range.from },
            { from: range.to, to: range.to + close.length },
          ],
          range: EditorSelection.range(range.from - open.length, range.to - open.length),
        }
      }
      return {
        changes: [
          { from: range.from, insert: open },
          { from: range.to, insert: close },
        ],
        range: EditorSelection.range(range.from + open.length, range.to + open.length),
      }
    })
    dispatch(state.update(changes, { scrollIntoView: true, userEvent: 'input' }))
    return true
  }
}

/** Inline code, or a fenced block when the selection spans lines. */
export const code: Command = (view) => {
  const { state } = view
  const multiLine = state.selection.ranges.some(
    (r) => state.doc.lineAt(r.from).number !== state.doc.lineAt(r.to).number,
  )
  if (!multiLine) return wrap('`')(view)
  const changes = state.changeByRange((range) => {
    const from = state.doc.lineAt(range.from).from
    const to = state.doc.lineAt(range.to).to
    return {
      changes: [
        { from, insert: '```\n' },
        { from: to, insert: '\n```' },
      ],
      range: EditorSelection.range(from + 4, to + 4),
    }
  })
  view.dispatch(state.update(changes, { scrollIntoView: true, userEvent: 'input' }))
  return true
}

/** A Markdown link target: percent-encoded parentheses and spaces, so the destination never ends early. */
export function linkTarget(url: string): string {
  return url.replace(/[()\s]/g, (ch) => (ch === '(' ? '%28' : ch === ')' ? '%29' : '%20'))
}

/** Link text with brackets escaped, so the text never ends the link early. */
export function linkText(text: string): string {
  return text.replace(/[[\]\\]/g, (ch) => `\\${ch}`)
}

/**
 * The URL a clipboard's plain text is, when it is a single absolute URL the preview would link (http, https or
 * mailto). A relative path, `javascript:` or anything with spaces is no URL.
 */
export function pastedUrl(text: string): string | undefined {
  const trimmed = text.trim()
  if (trimmed === '' || /\s/.test(trimmed) || !/^[a-z][a-z0-9+.-]*:/i.test(trimmed))
    return undefined
  try {
    new URL(trimmed)
  } catch {
    return undefined
  }
  return safeLinkHref(trimmed)
}

/** `⌘K`: the selection becomes a link's text with `url` selected to type over, or a URL selected becomes its target. */
export const link: Command = ({ state, dispatch }) => {
  const changes = state.changeByRange((range) => {
    const selected = state.sliceDoc(range.from, range.to)
    const url = pastedUrl(selected)
    if (url) {
      const insert = `[](${linkTarget(url)})`
      return {
        changes: { from: range.from, to: range.to, insert },
        range: EditorSelection.cursor(range.from + 1),
      }
    }
    const text = linkText(selected)
    const insert = `[${text}](url)`
    const at = range.from + text.length + 3
    return {
      changes: { from: range.from, to: range.to, insert },
      range: EditorSelection.range(at, at + 3),
    }
  })
  dispatch(state.update(changes, { scrollIntoView: true, userEvent: 'input' }))
  return true
}

/**
 * The paste rule: a non-empty selection and a clipboard that is a single safe URL make `[selection](url)`. Anything
 * else is the clipboard's plain text as typed. Returns the transaction.
 */
export function pasteTransaction(state: EditorState, text: string) {
  const url = pastedUrl(text)
  const main = state.selection.main
  if (url && !main.empty && state.selection.ranges.length === 1) {
    const label = state.sliceDoc(main.from, main.to)
    if (!label.includes('\n')) {
      const insert = `[${linkText(label)}](${linkTarget(url)})`
      return state.update({
        changes: { from: main.from, to: main.to, insert },
        selection: EditorSelection.cursor(main.from + insert.length),
        scrollIntoView: true,
        userEvent: 'input.paste',
      })
    }
  }
  return state.update(state.replaceSelection(text), {
    scrollIntoView: true,
    userEvent: 'input.paste',
  })
}

type ListKind = 'bullet' | 'ordered' | 'quote'

const LIST_MARK = /^(\s*)(?:[-*+]\s+(?:\[[ xX]\]\s+)?|\d{1,9}[.)]\s+)/
const QUOTE_MARK = /^(\s*)>\s?/

/**
 * `⌘⇧8`, `⌘⇧7` and `⌘⇧.`: every line of the selection becomes a bullet, a numbered item or a quote, or stops being
 * one when every line already is.
 */
export function toggleLines(kind: ListKind): Command {
  return ({ state, dispatch }) => {
    const lines: { from: number; text: string }[] = []
    const seen = new Set<number>()
    for (const range of state.selection.ranges) {
      const first = state.doc.lineAt(range.from).number
      const last = state.doc.lineAt(range.to).number
      for (let n = first; n <= last; n++) {
        if (seen.has(n)) continue
        seen.add(n)
        const line = state.doc.line(n)
        lines.push({ from: line.from, text: line.text })
      }
    }
    const has = (text: string) =>
      kind === 'quote'
        ? QUOTE_MARK.test(text)
        : kind === 'bullet'
          ? /^\s*[-*+]\s/.test(text)
          : /^\s*\d{1,9}[.)]\s/.test(text)
    const content = lines.filter((l) => l.text.trim() !== '')
    const remove = content.length > 0 && content.every((l) => has(l.text))
    const changes: ChangeSpec[] = []
    let number = 1
    for (const line of lines) {
      if (line.text.trim() === '' && lines.length > 1) continue
      const pattern = kind === 'quote' ? QUOTE_MARK : LIST_MARK
      const match = pattern.exec(line.text)
      const indent = match?.[1] ?? /^\s*/.exec(line.text)![0]
      const markEnd = match ? match[0].length : indent.length
      if (remove) {
        changes.push({ from: line.from + indent.length, to: line.from + markEnd })
      } else {
        const mark = kind === 'quote' ? '> ' : kind === 'bullet' ? '- ' : `${number++}. `
        const replaceTo = kind === 'quote' ? indent.length : markEnd
        changes.push({ from: line.from + indent.length, to: line.from + replaceTo, insert: mark })
      }
    }
    if (changes.length === 0) return false
    dispatch(state.update({ changes, scrollIntoView: true, userEvent: 'input' }))
    return true
  }
}

export const bold = wrap('**')
export const italic = wrap('_')
export const bulletList = toggleLines('bullet')
export const orderedList = toggleLines('ordered')
export const quote = toggleLines('quote')
