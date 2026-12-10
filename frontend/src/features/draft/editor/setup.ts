import { defaultKeymap, history, historyKeymap } from '@codemirror/commands'
import {
  deleteMarkupBackward,
  insertNewlineContinueMarkupCommand,
  markdownLanguage,
} from '@codemirror/lang-markdown'
import { syntaxTree } from '@codemirror/language'
import { EditorState, Prec, RangeSetBuilder, type Extension } from '@codemirror/state'
import {
  Decoration,
  EditorView,
  highlightSpecialChars,
  keymap,
  placeholder as placeholderText,
  ViewPlugin,
  type DecorationSet,
  type ViewUpdate,
} from '@codemirror/view'
import { INVISIBLE_SOURCE } from '../../review/markdown/text'
import {
  bold,
  bulletList,
  code,
  italic,
  link,
  orderedList,
  pasteTransaction,
  quote,
} from './commands'

/** What the editor calls back into, read at the time of the key press so the latest handlers run. */
export interface EditorCallbacks {
  onChange?: (value: string) => void
  onSave?: () => void
  onTogglePreview?: () => void
}

export interface EditorOptions {
  label: string
  placeholder?: string
  /** An element's ID that describes the editor, such as its shortcut hint. */
  describedBy?: string
  readOnly?: boolean
  callbacks: { current: EditorCallbacks }
}

/** Enter on an empty item ends the list at once, as GitHub's comment box does, rather than loosening it first */
const continueMarkup = insertNewlineContinueMarkupCommand({ nonTightLists: false })

/**
 * Invisible characters CodeMirror does not show by default: the pre-post check's whole list (U10-2), so what it flags
 * is a marker here too. CodeMirror joins the source into its own pattern with the `u` flag.
 */
const MORE_SPECIALS = new RegExp(INVISIBLE_SOURCE, 'u')

/**
 * The paste rule (UX §2.1): the clipboard's plain text only, never its HTML. A single safe URL over a selection
 * becomes a link, anything else is pasted as text.
 */
const plainPaste = EditorView.domEventHandlers({
  paste(event, view) {
    const text = event.clipboardData?.getData('text/plain') ?? ''
    event.preventDefault()
    if (view.state.readOnly || text === '') return true
    view.dispatch(pasteTransaction(view.state, text))
    return true
  },
})

/** Markdown marks shown with token colours. CSS classes, styled in `draft.css`. */
const NODE_CLASSES: Record<string, string> = {
  ATXHeading1: 'cm-md-heading',
  ATXHeading2: 'cm-md-heading',
  ATXHeading3: 'cm-md-heading',
  ATXHeading4: 'cm-md-heading',
  ATXHeading5: 'cm-md-heading',
  ATXHeading6: 'cm-md-heading',
  SetextHeading1: 'cm-md-heading',
  SetextHeading2: 'cm-md-heading',
  Emphasis: 'cm-md-em',
  StrongEmphasis: 'cm-md-strong',
  Strikethrough: 'cm-md-strike',
  InlineCode: 'cm-md-code',
  FencedCode: 'cm-md-code',
  CodeBlock: 'cm-md-code',
  URL: 'cm-md-url',
  Link: 'cm-md-link',
  Image: 'cm-md-link',
  HTMLTag: 'cm-md-html',
  HTMLBlock: 'cm-md-html',
  Comment: 'cm-md-html',
  CommentBlock: 'cm-md-html',
  Blockquote: 'cm-md-quote',
  HeaderMark: 'cm-md-mark',
  QuoteMark: 'cm-md-mark',
  ListMark: 'cm-md-mark',
  EmphasisMark: 'cm-md-mark',
  CodeMark: 'cm-md-mark',
  LinkMark: 'cm-md-mark',
  TaskMarker: 'cm-md-mark',
}

const marks = new Map<string, Decoration>()
function markFor(cls: string): Decoration {
  let mark = marks.get(cls)
  if (!mark) {
    mark = Decoration.mark({ class: cls })
    marks.set(cls, mark)
  }
  return mark
}

function decorate(view: EditorView): DecorationSet {
  const found: { from: number; to: number; cls: string }[] = []
  const tree = syntaxTree(view.state)
  for (const { from, to } of view.visibleRanges) {
    tree.iterate({
      from,
      to,
      enter: (node) => {
        const cls = NODE_CLASSES[node.name]
        if (cls && node.to > node.from) found.push({ from: node.from, to: node.to, cls })
      },
    })
  }
  found.sort((a, b) => a.from - b.from || b.to - a.to)
  const builder = new RangeSetBuilder<Decoration>()
  for (const { from, to, cls } of found) builder.add(from, to, markFor(cls))
  return builder.finish()
}

/** Markdown syntax colours from the node names, with no highlighting package. */
const markdownMarks = ViewPlugin.fromClass(
  class {
    decorations: DecorationSet
    constructor(view: EditorView) {
      this.decorations = decorate(view)
    }
    update(update: ViewUpdate) {
      if (
        update.docChanged ||
        update.viewportChanged ||
        syntaxTree(update.state) !== syntaxTree(update.startState)
      ) {
        this.decorations = decorate(update.view)
      }
    }
  },
  { decorations: (plugin) => plugin.decorations },
)

/** The look, from the app's tokens: one theme that follows light and dark through the CSS variables. */
const tokenTheme = EditorView.theme({
  '&': {
    color: 'var(--sk-fg)',
    backgroundColor: 'var(--sk-bg)',
    fontSize: 'var(--sk-text-prose)',
  },
  '&.cm-focused': { outline: 'none' },
  '.cm-scroller': {
    fontFamily: 'var(--sk-font-ui)',
    lineHeight: 'var(--sk-leading-prose)',
  },
  '.cm-content': {
    padding: 'var(--sk-space-2) 0',
    caretColor: 'var(--sk-fg)',
  },
  '.cm-line': { padding: '0 var(--sk-space-3)' },
  '.cm-cursor, .cm-dropCursor': { borderLeftColor: 'var(--sk-fg)' },
  '&.cm-focused > .cm-scroller > .cm-selectionLayer .cm-selectionBackground, .cm-selectionBackground, ::selection':
    { backgroundColor: 'var(--sk-accent-subtle)' },
  '.cm-placeholder': { color: 'var(--sk-fg-muted)' },
  '.cm-specialChar': { color: 'var(--sk-danger)' },
})

/** Everything the editor is made of, in one list (UX §1.7, §2.1). */
export function editorExtensions(options: EditorOptions): Extension[] {
  const { callbacks } = options
  const call = (name: 'onSave' | 'onTogglePreview') => () => {
    const handler = callbacks.current[name]
    if (!handler) return false
    handler()
    return true
  }
  return [
    markdownLanguage,
    history(),
    EditorView.lineWrapping,
    highlightSpecialChars({ addSpecialChars: MORE_SPECIALS }),
    markdownMarks,
    plainPaste,
    // Before the default keymap: Enter continues a list, Backspace on an empty item ends it, and the shortcuts win
    // over the defaults that share their keys (⌘I, ⌘Enter)
    Prec.high(
      keymap.of([
        { key: 'Enter', run: continueMarkup },
        { key: 'Backspace', run: deleteMarkupBackward },
        { key: 'Mod-b', run: bold, preventDefault: true },
        { key: 'Mod-i', run: italic, preventDefault: true },
        { key: 'Mod-k', run: link, preventDefault: true },
        { key: 'Mod-e', run: code, preventDefault: true },
        { key: 'Mod-Shift-7', run: orderedList, preventDefault: true },
        { key: 'Mod-Shift-8', run: bulletList, preventDefault: true },
        { key: 'Mod-Shift-.', run: quote, preventDefault: true },
        { key: 'Mod-Enter', run: call('onSave'), preventDefault: true },
        { key: 'Mod-Shift-p', run: call('onTogglePreview'), preventDefault: true },
      ]),
    ),
    keymap.of([...historyKeymap, ...defaultKeymap]),
    tokenTheme,
    EditorView.contentAttributes.of({
      'aria-label': options.label,
      'aria-multiline': 'true',
      ...(options.describedBy ? { 'aria-describedby': options.describedBy } : {}),
    }),
    ...(options.placeholder ? [placeholderText(options.placeholder)] : []),
    ...(options.readOnly ? [EditorState.readOnly.of(true), EditorView.editable.of(false)] : []),
    EditorView.updateListener.of((update) => {
      if (update.docChanged) callbacks.current.onChange?.(update.state.doc.toString())
    }),
  ]
}
