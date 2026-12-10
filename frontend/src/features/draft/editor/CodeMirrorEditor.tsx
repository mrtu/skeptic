import { EditorState } from '@codemirror/state'
import { EditorView } from '@codemirror/view'
import { useEffect, useRef } from 'react'
import { editorExtensions, type EditorCallbacks } from './setup'

export interface CodeMirrorEditorProps extends EditorCallbacks {
  value: string
  label: string
  placeholder?: string
  describedBy?: string
  readOnly?: boolean
  autoFocus?: boolean
  className?: string
  /** Hands the view to the caller, for tests and focus. */
  onView?: (view: EditorView | undefined) => void
}

/**
 * CodeMirror 6 on a plain-text document (UX §2.1): the text is never parsed as HTML, the clipboard is read as plain
 * text only. Loaded in its own chunk through `MarkdownEditor`. The value is controlled: a new value from outside
 * (a fix, a conflict resolved) replaces the document as one undoable change.
 */
export default function CodeMirrorEditor({
  value,
  label,
  placeholder,
  describedBy,
  readOnly = false,
  autoFocus = false,
  className,
  onView,
  onChange,
  onSave,
  onTogglePreview,
}: CodeMirrorEditorProps) {
  const host = useRef<HTMLDivElement>(null)
  const view = useRef<EditorView | undefined>(undefined)
  const callbacks = useRef<EditorCallbacks>({ onChange, onSave, onTogglePreview })
  callbacks.current = { onChange, onSave, onTogglePreview }

  // One view per mount and options; the value is synced below
  useEffect(() => {
    if (!host.current) return
    const created = new EditorView({
      parent: host.current,
      state: EditorState.create({
        doc: value,
        extensions: editorExtensions({ label, placeholder, describedBy, readOnly, callbacks }),
      }),
    })
    view.current = created
    onView?.(created)
    if (autoFocus) created.focus()
    return () => {
      onView?.(undefined)
      created.destroy()
      view.current = undefined
    }
    // The value is applied by the effect below, not by a new view
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [label, placeholder, describedBy, readOnly])

  useEffect(() => {
    const current = view.current
    if (!current) return
    const doc = current.state.doc.toString()
    if (doc === value) return
    current.dispatch({
      changes: { from: 0, to: doc.length, insert: value },
      userEvent: 'input.replace',
    })
  }, [value])

  return <div ref={host} className={['md-editor', className].filter(Boolean).join(' ')} />
}
