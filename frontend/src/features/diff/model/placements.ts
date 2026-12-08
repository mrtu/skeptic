import type { DiffMode, Hunk, Side } from '../types'
import { baseToHeadLine } from './text'
import type { ZoneItem } from './zones'

export interface EditorZone {
  key: string
  editor: 'original' | 'modified'
  afterLineNumber: number
  items: ZoneItem[]
}

/**
 * Where each zone goes in the Monaco diff editor. Split view: base anchors in the original editor,
 * head anchors in the modified one. Unified view shows only the modified editor's zones, so base
 * anchors move to the matching head line. Zones that land on the same line merge.
 */
export function editorZones(
  bySlot: ReadonlyMap<string, ZoneItem[]>,
  mode: DiffMode,
  hunks: readonly Hunk[],
): EditorZone[] {
  const zones = new Map<string, EditorZone>()
  for (const [slot, items] of bySlot) {
    const [side, lineText] = slot.split(':') as [Side, string]
    const line = Number(lineText)
    const editor = side === 'BASE' && mode === 'split' ? 'original' : 'modified'
    const afterLineNumber =
      side === 'BASE' && mode === 'unified' ? baseToHeadLine(hunks, line) : line
    const key = `${editor}:${afterLineNumber}`
    const zone = zones.get(key)
    if (zone) zone.items.push(...items)
    else zones.set(key, { key, editor, afterLineNumber, items: [...items] })
  }
  return [...zones.values()].sort(
    (a, b) => a.editor.localeCompare(b.editor) || a.afterLineNumber - b.afterLineNumber,
  )
}

const LANGUAGES: Record<string, string> = {
  java: 'java',
  kt: 'kotlin',
  ts: 'typescript',
  tsx: 'typescript',
  js: 'javascript',
  jsx: 'javascript',
  mjs: 'javascript',
  json: 'json',
  md: 'markdown',
  py: 'python',
  yaml: 'yaml',
  yml: 'yaml',
  xml: 'xml',
  sql: 'sql',
  go: 'go',
  sh: 'shell',
  css: 'css',
  scss: 'scss',
  html: 'html',
  gradle: 'java',
  kts: 'kotlin',
  proto: 'protobuf',
}

/** The Monaco language for a path, by extension. */
export function languageOf(path: string): string {
  const name = path.slice(path.lastIndexOf('/') + 1)
  const dot = name.lastIndexOf('.')
  if (dot <= 0) return 'plaintext'
  return LANGUAGES[name.slice(dot + 1).toLowerCase()] ?? 'plaintext'
}
