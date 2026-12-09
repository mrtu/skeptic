import { Editor } from '@monaco-editor/react'
import type * as Monaco from 'monaco-editor'
import { useEffect, useRef, useState } from 'react'
import { languageOf } from '../../diff/model/placements'
import { attachCodeNavigation, codeUri, type CodeNavigationOptions } from '../monaco/navigation'

export interface CodeEditorProps extends Omit<CodeNavigationOptions, 'binding'> {
  sha: string
  path: string
  content: string
  line?: number
  column?: number
  /**
   * Changes on every navigation the screen makes, so the line is revealed again even when the place is the one the
   * URL already names (UI4-3): F12 on a call of the method the URL points at changes no other prop.
   */
  reveal?: number
}

/**
 * One file at a commit in a read-only Monaco editor with code navigation. A lazy chunk: Monaco loads with it.
 * Each file has its own model, named by its commit and path, and models stay for the session, so going back
 * and peeking are instant.
 */
export default function CodeEditor({
  sha,
  path,
  content,
  line,
  column,
  reveal,
  ...handlers
}: CodeEditorProps) {
  const [editor, setEditor] = useState<Monaco.editor.IStandaloneCodeEditor>()
  // The editor keeps one set of handlers. They read the latest props through this ref
  const latest = useRef(handlers)
  latest.current = handlers

  useEffect(() => {
    if (!editor) return
    const { onCompareWithBase, onAddFinding } = latest.current
    return attachCodeNavigation(editor, {
      onNavigate: (location) => latest.current.onNavigate(location),
      onAction: (action, position) => latest.current.onAction?.(action, position),
      onCursor: (position) => latest.current.onCursor?.(position),
      onBack: () => latest.current.onBack?.(),
      onForward: () => latest.current.onForward?.(),
      ...(onCompareWithBase
        ? { onCompareWithBase: () => latest.current.onCompareWithBase?.() }
        : {}),
      ...(onAddFinding ? { onAddFinding: (lines) => latest.current.onAddFinding?.(lines) } : {}),
    })
    // The menu is built once per editor. Offering compare or add finding is fixed for its life
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [editor])

  // Reveal the requested line once the file's model is in the editor, and again on every navigation
  useEffect(() => {
    if (!editor || !line) return
    const model = editor.getModel()
    if (!model || model.uri.toString() !== codeUri(sha, path).toString()) return
    const target = { lineNumber: Math.min(line, model.getLineCount()), column: column ?? 1 }
    editor.setPosition(target, 'api')
    editor.revealLineInCenter(target.lineNumber)
  }, [editor, sha, path, line, column, reveal])

  return (
    <div className="code-editor" data-path={path}>
      <Editor
        height="75vh"
        path={codeUri(sha, path).toString()}
        language={languageOf(path)}
        value={content}
        keepCurrentModel
        onMount={(mounted) => setEditor(mounted)}
        options={{
          readOnly: true,
          domReadOnly: true,
          minimap: { enabled: false },
          scrollBeyondLastLine: false,
          automaticLayout: true,
          glyphMargin: false,
          renderValidationDecorations: 'off',
        }}
      />
    </div>
  )
}
