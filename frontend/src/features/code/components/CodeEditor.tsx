import { Editor } from '@monaco-editor/react'
import type * as Monaco from 'monaco-editor'
import { useEffect, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import { AnnotationZones, kindSpec, markLabel, strongestTone } from '../../annotations'
import { languageOf } from '../../diff/model/placements'
import { revealInvisible } from '../../review/markdown'
import type { LineAnnotations } from '../annotations'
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
  /** A PR's annotations on this file (REF-5): zones under their lines, and gutter marks. */
  zones?: readonly LineAnnotations[]
  marks?: readonly LineAnnotations[]
}

interface Host {
  key: string
  node: HTMLElement
  zone: LineAnnotations
}

/** Markdown's own characters escaped, so a title is shown as the text it is. */
function escapeMarkdown(text: string): string {
  return text.replace(/[\\`*_{}[\]()#+\-.!|<>~&:]/g, (c) => `\\${c}`)
}

const NONE: readonly LineAnnotations[] = []

/**
 * One file at a commit in a read-only Monaco editor with code navigation. A lazy chunk: Monaco loads with it.
 * Each file has its own model, named by its commit and path, and models stay for the session, so going back
 * and peeking are instant.
 *
 * With a PR's annotations, each line's zones are Monaco view zones whose DOM nodes React fills through portals, with
 * the same renderers and sanitiser as the diff, and each line's gutter mark is a glyph in the strongest tone with the
 * titles, escaped, in its hover.
 */
export default function CodeEditor({
  sha,
  path,
  content,
  line,
  column,
  reveal,
  zones = NONE,
  marks = NONE,
  offerNote = false,
  ...handlers
}: CodeEditorProps) {
  const [editor, setEditor] = useState<Monaco.editor.IStandaloneCodeEditor>()
  const [hosts, setHosts] = useState<Host[]>([])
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
      ...(offerNote ? { offerNote } : {}),
    })
    // The menu is built once per editor, and again when "Add a note" is offered or taken away (its flag loads late).
    // Offering compare or add finding is fixed for its life
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [editor, offerNote])

  // Reveal the requested line once the file's model is in the editor, and again on every navigation
  useEffect(() => {
    if (!editor || !line) return
    const model = editor.getModel()
    if (!model || model.uri.toString() !== codeUri(sha, path).toString()) return
    const target = { lineNumber: Math.min(line, model.getLineCount()), column: column ?? 1 }
    editor.setPosition(target, 'api')
    editor.revealLineInCenter(target.lineNumber)
  }, [editor, sha, path, line, column, reveal])

  // Zones under their lines, sized to what React draws in them
  useEffect(() => {
    if (!editor || zones.length === 0) return
    const last = editor.getModel()?.getLineCount() ?? Number.MAX_SAFE_INTEGER
    const added: string[] = []
    const observers: ResizeObserver[] = []
    const next: Host[] = zones.map((zone) => {
      const domNode = document.createElement('div')
      domNode.className = 'diff-zone-host code-zone-host'
      const node = document.createElement('div')
      domNode.appendChild(node)
      const viewZone = {
        afterLineNumber: Math.min(zone.line, last),
        heightInPx: 48,
        domNode,
        suppressMouseDown: true,
      }
      let id = ''
      editor.changeViewZones((accessor) => {
        id = accessor.addZone(viewZone)
      })
      added.push(id)
      const observer = new ResizeObserver(() => {
        const height = node.offsetHeight + 8
        if (height !== viewZone.heightInPx) {
          viewZone.heightInPx = height
          editor.changeViewZones((accessor) => accessor.layoutZone(id))
        }
      })
      observer.observe(node)
      observers.push(observer)
      return { key: `${zone.line}`, node, zone }
    })
    setHosts(next)
    return () => {
      observers.forEach((o) => o.disconnect())
      editor.changeViewZones((accessor) => added.forEach((id) => accessor.removeZone(id)))
      setHosts([])
    }
  }, [editor, zones])

  // Gutter marks: a glyph on each line with annotations, in the strongest tone, named in its hover
  useEffect(() => {
    if (!editor || marks.length === 0) return
    const collection = editor.createDecorationsCollection(
      marks.map((mark) => {
        const tone = strongestTone(
          mark.items.map((i) => kindSpec(i.annotation.kind).renderers.mark(i.annotation).tone),
        )
        return {
          range: {
            startLineNumber: mark.line,
            startColumn: 1,
            endLineNumber: mark.line,
            endColumn: 1,
          },
          options: {
            glyphMarginClassName: `ann-glyph sk-tone-${tone}`,
            // Untrusted titles: escaped, so Monaco's Markdown shows them as text, with no HTML and no links
            glyphMarginHoverMessage: {
              value: [markLabel(mark.items), ...mark.items.map((i) => i.annotation.title)]
                .map((text) => escapeMarkdown(revealInvisible(text)))
                .join('\n\n'),
              isTrusted: false,
              supportHtml: false,
            },
          },
        }
      }),
    )
    return () => collection.clear()
  }, [editor, marks])

  return (
    <div className="code-editor" data-path={path}>
      <Editor
        height="100%"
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
          // The editor's options are applied again on every render: the margin follows the marks from here
          glyphMargin: marks.length > 0,
          renderValidationDecorations: 'off',
        }}
      />
      {hosts.map(({ key, node, zone }) =>
        createPortal(<AnnotationZones items={zone.items} />, node, key),
      )}
    </div>
  )
}
