import { DiffEditor, type MonacoDiffEditor } from '@monaco-editor/react'
// Monaco and its workers load with this lazy chunk, not with the entry bundle (U3-2)
import '../../../monaco/setup'
import { useEffect, useMemo, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import { useSourceTexts } from '../api'
import { editorZones, languageOf, type EditorZone } from '../model/placements'
import { baseToHeadLine } from '../model/text'
import type { PlacedZones } from '../model/zones'
import type { DiffMode, FileDiff } from '../types'
import { ZoneList } from './ZoneList'
import { FLASH_MS, useDiffActions, type FlashTarget } from './DiffActions'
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
  /** Lines to reveal and flash after a jump to a finding or hint (P9). */
  flash?: FlashTarget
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
export default function FocusedDiff({
  pr,
  head,
  mergeBase,
  diff,
  zones,
  mode,
  flash,
}: FocusedDiffProps) {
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
        onCursor: (position) => latest.current.followCursor?.(position),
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
        // A finding far from a change sits in a hidden unchanged region: its zone is shown there all the same, so
        // a jump to it lands on something (wave THR review, F31-1)
        showInHiddenAreas: true,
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

  // A jump here reveals the lines in the side they are on and flashes them
  useEffect(() => {
    if (!editor || !flash) return
    const side =
      flash.side === 'BASE' && mode === 'split'
        ? editor.getOriginalEditor()
        : editor.getModifiedEditor()
    const start =
      flash.side === 'BASE' && mode !== 'split'
        ? baseToHeadLine(diff.hunks, flash.start)
        : flash.start
    const end =
      flash.side === 'BASE' && mode !== 'split' ? baseToHeadLine(diff.hunks, flash.end) : flash.end
    side.revealLineInCenter(start)
    const decorations = side.createDecorationsCollection([
      {
        range: { startLineNumber: start, startColumn: 1, endLineNumber: end, endColumn: 1 },
        options: { isWholeLine: true, className: 'diff-flash-line' },
      },
    ])
    const timer = setTimeout(() => decorations.clear(), FLASH_MS)
    return () => {
      clearTimeout(timer)
      decorations.clear()
    }
  }, [editor, flash, mode, diff.hunks])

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
        height="60vh"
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
