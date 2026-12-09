import { DiffEditor, type MonacoDiffEditor } from '@monaco-editor/react'
// Monaco and its workers load with this lazy chunk, not with the entry bundle (U3-2)
import '../../../monaco/setup'
import { useEffect, useMemo, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import { useSourceTexts } from '../api'
import { editorZones, languageOf, type EditorZone } from '../model/placements'
import type { PlacedZones } from '../model/zones'
import type { DiffMode, FileDiff } from '../types'
import { ZoneList } from './ZoneList'
import { useDiffActions } from './DiffActions'
import { codeHref } from '../../code/location'

// The code feature's navigation module, loaded with this lazy chunk: Monaco never joins the entry bundle
const loadDiffNavigation = () => import('../../code/monaco/diff')

export interface FocusedDiffProps {
  pr: number
  head?: string
  mergeBase?: string
  diff: FileDiff
  zones: PlacedZones
  mode: DiffMode
}

interface Host {
  zone: EditorZone
  node: HTMLElement
}

/**
 * The focused file in a Monaco diff editor (S2: one editor at a time). Zones are Monaco view zones
 * whose DOM nodes React fills through portals, so they use the same components, and the same
 * sanitiser, as the light diff.
 */
export default function FocusedDiff({ pr, head, mergeBase, diff, zones, mode }: FocusedDiffProps) {
  const source = useSourceTexts(pr, head, diff, mergeBase)
  const [editor, setEditor] = useState<MonacoDiffEditor>()
  const [hosts, setHosts] = useState<Host[]>([])
  const placements = useMemo(
    () => editorZones(zones.bySlot, mode, diff.hunks),
    [zones, mode, diff.hunks],
  )

  // Code navigation on both sides (UI-4): F12, the context menu, the symbol panel and "Add finding here". The
  // handlers are read through a ref, so a new callback from the workspace does not attach again
  const actions = useDiffActions()
  const latest = useRef(actions)
  useEffect(() => {
    latest.current = actions
  })
  const at = head ?? diff.head
  const canAdd = actions.addFinding !== undefined
  useEffect(() => {
    if (!editor || !at) return
    let detach: (() => void) | undefined
    let gone = false
    void loadDiffNavigation().then(({ attachDiffNavigation }) => {
      if (gone) return
      const base = mergeBase ?? diff.mergeBase
      detach = attachDiffNavigation(editor, {
        head: at,
        ...(base ? { mergeBase: base } : {}),
        path: diff.path,
        ...(diff.basePath ? { basePath: diff.basePath } : {}),
        onNavigate: (location) => {
          const go = latest.current.navigateCode
          if (go) go(location)
          else window.location.assign(codeHref(location))
        },
        onAction: (action, position) => latest.current.showSymbol?.(action, position),
        onCursor: (position) => latest.current.showSymbol?.('symbol', position),
        ...(canAdd
          ? {
              onAddFinding: (lines: { start: number; end: number }) => {
                const base = editor.getOriginalEditor().hasTextFocus()
                latest.current.addFinding?.({
                  path: base ? (diff.basePath ?? diff.path) : diff.path,
                  side: base ? 'BASE' : 'HEAD',
                  lines,
                  head: at,
                })
              },
            }
          : {}),
      })
    })
    return () => {
      gone = true
      detach?.()
    }
  }, [editor, at, mergeBase, diff.mergeBase, diff.path, diff.basePath, canAdd])

  useEffect(() => {
    if (!editor) return
    const added: { target: ReturnType<MonacoDiffEditor['getModifiedEditor']>; id: string }[] = []
    const observers: ResizeObserver[] = []
    const next: Host[] = placements.map((zone) => {
      const target =
        zone.editor === 'original' ? editor.getOriginalEditor() : editor.getModifiedEditor()
      const domNode = document.createElement('div')
      domNode.className = 'diff-zone-host'
      const node = document.createElement('div')
      domNode.appendChild(node)
      const viewZone = {
        afterLineNumber: zone.afterLineNumber,
        heightInPx: 48,
        domNode,
        suppressMouseDown: true,
      }
      let id = ''
      target.changeViewZones((accessor) => {
        id = accessor.addZone(viewZone)
      })
      added.push({ target, id })
      const observer = new ResizeObserver(() => {
        const height = node.offsetHeight + 8
        if (height !== viewZone.heightInPx) {
          viewZone.heightInPx = height
          target.changeViewZones((accessor) => accessor.layoutZone(id))
        }
      })
      observer.observe(node)
      observers.push(observer)
      return { zone, node }
    })
    setHosts(next)
    return () => {
      observers.forEach((observer) => observer.disconnect())
      for (const { target, id } of added) {
        target.changeViewZones((accessor) => accessor.removeZone(id))
      }
      setHosts([])
    }
  }, [editor, placements])

  if (source.isPending) return <div className="focused-diff-loading">Opening the editor...</div>
  if (source.isError) return <div className="diff-error">Could not open the editor</div>

  return (
    <div className="focused-diff" data-source={source.data.from}>
      {source.data.from === 'hunks' && (
        <p className="focused-diff-note">
          Only the changed lines are available, so lines outside the hunks are blank.
        </p>
      )}
      <DiffEditor
        height="70vh"
        language={languageOf(diff.path)}
        original={source.data.original}
        modified={source.data.modified}
        onMount={(mounted) => setEditor(mounted)}
        options={{
          readOnly: true,
          originalEditable: false,
          renderSideBySide: mode === 'split',
          useInlineViewWhenSpaceIsLimited: false,
          hideUnchangedRegions: { enabled: true },
          minimap: { enabled: false },
          scrollBeyondLastLine: false,
          automaticLayout: true,
        }}
      />
      {hosts.map(({ zone, node }) => createPortal(<ZoneList items={zone.items} />, node, zone.key))}
    </div>
  )
}
