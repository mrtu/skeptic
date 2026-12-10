import { lazy, Suspense, useEffect, useId, useRef, useState } from 'react'
import { SafeMarkdown } from '../../review/markdown'
import { Kbd } from '../../../ui'
import type { CodeMirrorEditorProps } from './CodeMirrorEditor'

// CodeMirror loads with the first editor shown, never with the entry bundle
const CodeMirrorEditor = lazy(() => import('./CodeMirrorEditor'))

export type MarkdownEditorProps = CodeMirrorEditorProps

/**
 * The Markdown editor (UX §2.1), reusable wherever the user writes Markdown that GitHub will receive: CodeMirror 6 with
 * list continuation, the shortcuts of UX §1.7 and paste-to-link. Until its chunk arrives, the text shows as it is.
 */
export function MarkdownEditor(props: MarkdownEditorProps) {
  return (
    <Suspense
      fallback={
        <div className="md-editor md-editor-loading" aria-busy="true" aria-label={props.label}>
          <pre>{props.value}</pre>
        </div>
      }
    >
      <CodeMirrorEditor {...props} />
    </Suspense>
  )
}

export type FieldMode = 'write' | 'preview'

export interface MarkdownFieldProps extends Omit<
  MarkdownEditorProps,
  'onTogglePreview' | 'describedBy'
> {
  mode?: FieldMode
  defaultMode?: FieldMode
  onMode?: (mode: FieldMode) => void
  /** What the preview says when the text is empty. */
  emptyPreview?: string
  /** Extra controls on the right of the Write and Preview toggle. */
  tools?: React.ReactNode
}

/**
 * Write and Preview (`⌘⇧P`): the editor, or the text rendered through `SafeMarkdown`, the one sanitiser (no raw
 * HTML, no remote images, links checked, bidi shown).
 */
export function MarkdownField({
  mode: controlled,
  defaultMode = 'write',
  onMode,
  emptyPreview = 'Nothing to preview',
  tools,
  ...editor
}: MarkdownFieldProps) {
  const [own, setOwn] = useState<FieldMode>(defaultMode)
  const mode = controlled ?? own
  const hint = useId()
  const setMode = (next: FieldMode) => {
    if (controlled === undefined) setOwn(next)
    onMode?.(next)
  }
  // ⌘⇧P keeps the keyboard where it was: the preview takes focus, and the editor again on the way back
  const [byKey, setByKey] = useState(false)
  const toggle = () => {
    setByKey(true)
    setMode(mode === 'write' ? 'preview' : 'write')
  }
  const preview = useRef<HTMLDivElement>(null)
  useEffect(() => {
    if (byKey && mode === 'preview') preview.current?.focus()
  }, [byKey, mode])
  return (
    <div className="md-field" data-mode={mode}>
      <div className="md-field-bar">
        <div role="group" aria-label={`${editor.label}: write or preview`} className="md-toggle">
          <button
            type="button"
            aria-pressed={mode === 'write'}
            className="md-toggle-button"
            onClick={() => {
              setByKey(false)
              setMode('write')
            }}
          >
            Write
          </button>
          <button
            type="button"
            aria-pressed={mode === 'preview'}
            className="md-toggle-button"
            onClick={() => {
              setByKey(false)
              setMode('preview')
            }}
          >
            Preview
          </button>
        </div>
        <span className="md-field-spacer" />
        {tools}
      </div>
      {mode === 'write' ? (
        <>
          <MarkdownEditor
            {...editor}
            autoFocus={editor.autoFocus || byKey}
            describedBy={hint}
            onTogglePreview={toggle}
          />
          <p id={hint} className="md-hint">
            Markdown. <Kbd keys="meta+b" /> bold, <Kbd keys="meta+k" /> link,{' '}
            <Kbd keys="meta+shift+p" /> preview
            {editor.onSave ? (
              <>
                , <Kbd keys="meta+enter" /> save
              </>
            ) : null}
            . Paste a URL over text to link it.
          </p>
        </>
      ) : (
        // Focusable so ⌘⇧P can come back to Write from the keyboard
        <div
          ref={preview}
          className="md-preview"
          tabIndex={0}
          aria-label={`${editor.label}: preview`}
          onKeyDown={(event) => {
            if (
              (event.metaKey || event.ctrlKey) &&
              event.shiftKey &&
              event.key.toLowerCase() === 'p'
            ) {
              event.preventDefault()
              toggle()
            }
          }}
        >
          {editor.value.trim() === '' ? (
            <p className="md-preview-empty">{emptyPreview}</p>
          ) : (
            <SafeMarkdown>{editor.value}</SafeMarkdown>
          )}
        </div>
      )}
    </div>
  )
}
