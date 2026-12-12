import { QueryClientContext } from '@tanstack/react-query'
import {
  Fragment,
  useContext,
  useEffect,
  useMemo,
  useRef,
  useState,
  type ClipboardEvent,
} from 'react'
import { Button, Tooltip } from '../../../ui'
import { diffKeys } from '../api'
import { CodeText } from '../highlight/CodeText'
import '../highlight/highlight.css'
import type { Highlight, HighlightSource, HighlightStatus } from '../highlight/types'
import { useHighlight } from '../highlight/useHighlight'
import { splitRows, unifiedRows, type Row, type SplitRow } from '../model/rows'
import { slotsOf } from '../model/zones'
import { AnnotationRows, GutterMark, markLabel } from '../../annotations'
import type { PlacedZones, ZoneItem } from '../model/zones'
import type { DiffLine, DiffMode, FileDiff, Hunk } from '../types'
import { useNearViewport } from '../useNearViewport'
import type { FlashTarget } from './DiffActions'
import { ZoneList } from './ZoneList'

interface LightDiffProps {
  hunks: readonly Hunk[]
  zones: PlacedZones
  mode: DiffMode
  /** Past this many added and removed lines the diff waits for "Load diff". */
  lineLimit?: number
  /** Lines flashed after a jump to a finding or hint (P9). */
  flash?: FlashTarget
  /**
   * The file and commits the hunks come from, to colour them (UX-14). Without it the light diff finds them in the
   * query cache by the hunks, the `useFileDiff` data they are part of.
   */
  source?: HighlightSource
  /** Told how far the colours are, so the file's header can say why a file stays plain. */
  onHighlightStatus?: (status: HighlightStatus) => void
}

/** Whether a line is among the flashed ones, on the flashed side. */
function flashes(line: DiffLine, flash: FlashTarget | undefined): boolean {
  if (!flash) return false
  const at =
    flash.side === 'BASE'
      ? line.kind === 'ADDED'
        ? undefined
        : line.baseLine
      : line.kind === 'REMOVED'
        ? undefined
        : line.headLine
  return at !== undefined && at >= flash.start && at <= flash.end
}

/** The changed lines past which a diff is not rendered until asked, as the contract's `tooLarge`. */
export const LARGE_DIFF_LINES = 3000

const MARKERS: Record<DiffLine['kind'], string> = { CONTEXT: ' ', ADDED: '+', REMOVED: '-' }

function changedLines(hunks: readonly Hunk[]): number {
  return hunks.reduce(
    (sum, hunk) => sum + hunk.lines.filter((line) => line.kind !== 'CONTEXT').length,
    0,
  )
}

/** The query key's first part of a file's diff, to find the diff the hunks belong to. */
const DIFF_KEY = diffKeys.diff(0, undefined, '')[0]

/**
 * The file a light diff's hunks come from, read from the query cache: the `useFileDiff` data whose hunks they are.
 * The commit is the diff's own, or the head the query asked for.
 */
function useCachedSource(hunks: readonly Hunk[], given: HighlightSource | undefined) {
  const client = useContext(QueryClientContext)
  return useMemo((): HighlightSource | undefined => {
    if (given || !client) return given
    for (const query of client.getQueryCache().findAll({ queryKey: [DIFF_KEY] })) {
      const data = query.state.data as FileDiff | undefined
      if (data?.hunks !== hunks) continue
      const asked = query.queryKey[2]
      const head =
        data.head ?? (typeof asked === 'string' && asked !== 'latest' ? asked : undefined)
      return {
        path: data.path,
        change: data.change,
        ...(data.basePath ? { basePath: data.basePath } : {}),
        ...(head ? { head } : {}),
        ...(data.mergeBase ? { mergeBase: data.mergeBase } : {}),
      }
    }
    return undefined
  }, [client, hunks, given])
}

/**
 * Copies the selected code as plain text only: the browser would add HTML with the token colours inlined. Copying
 * inside a field of a zone is left to the field.
 */
function copyPlain(event: ClipboardEvent<HTMLTableElement>) {
  const target = event.target as Element
  if (target.closest?.('input, textarea, [contenteditable="true"]')) return
  const selection = window.getSelection()
  if (!selection || selection.isCollapsed) return
  event.clipboardData.setData('text/plain', selection.toString())
  event.preventDefault()
}

/**
 * The stacked diff (S2 option B): line numbers, markers and text, no editor. The text is coloured by Lezer once the
 * table comes near the viewport (UX-14), and shows plain until then. Zones sit under their anchored lines. Diff text is
 * only ever a text node, inside token spans or not. A diff with more changed lines than the limit (a lock file,
 * generated code) is not rendered until asked, as on GitHub.
 */
export function LightDiff({ lineLimit = LARGE_DIFF_LINES, ...props }: LightDiffProps) {
  const changed = useMemo(() => changedLines(props.hunks), [props.hunks])
  const [load, setLoad] = useState(false)
  if (changed > lineLimit && !load) {
    return (
      <div className="diff-large">
        <p className="diff-note">Large diff not rendered</p>
        <p className="diff-note">
          {changed} changed lines. Rendering them all can slow the page down.
        </p>
        <Button size="sm" onClick={() => setLoad(true)}>
          Load diff
        </Button>
      </div>
    )
  }
  return <DiffTable {...props} />
}

/** Colours start within this distance of the viewport: only files in or near view are parsed. */
const HIGHLIGHT_MARGIN = '400px'

function DiffTable({
  hunks,
  zones,
  mode,
  flash,
  source: given,
  onHighlightStatus,
}: Omit<LightDiffProps, 'lineLimit'>) {
  const tableRef = useRef<HTMLTableElement>(null)
  const near = useNearViewport(tableRef, HIGHLIGHT_MARGIN)
  // Near and laid out: a table with no box (in a hidden pane, or where there is no layout) is not parsed
  const [shown, setShown] = useState(false)
  useEffect(() => {
    if (near && !shown && (tableRef.current?.offsetHeight ?? 0) > 0) setShown(true)
  }, [near, shown])
  const source = useCachedSource(hunks, given)
  const highlight = useHighlight(hunks, source, shown)
  useEffect(() => {
    onHighlightStatus?.(highlight.status)
  }, [highlight.status, onHighlightStatus])
  const [expanded, setExpanded] = useState<ReadonlySet<string>>(() => new Set())
  // A line with a zone or a gutter mark is never folded away
  const occupied = useMemo(() => new Set([...zones.bySlot.keys(), ...zones.marks.keys()]), [zones])
  const rows = useMemo(() => unifiedRows(hunks, occupied, expanded), [hunks, occupied, expanded])
  const expand = (key: string) => setExpanded((current) => new Set(current).add(key))
  // The lines whose gutter mark is open: their annotations listed under them
  const [peeks, setPeeks] = useState<ReadonlySet<string>>(() => new Set())
  const peek = (key: string) =>
    setPeeks((current) => {
      const next = new Set(current)
      if (!next.delete(key)) next.add(key)
      return next
    })
  const gutter: Gutter = { zones, peeks, peek }

  return (
    <>
      {highlight.status === 'large' && !onHighlightStatus && (
        <Tooltip content="Over 512 KiB or 20,000 lines, so the diff shows it plain">
          <span className="light-diff-plain-note" tabIndex={0}>
            Not coloured: too large
          </span>
        </Tooltip>
      )}
      <table
        ref={tableRef}
        className={`light-diff light-diff-${mode}`}
        data-highlight={highlight.status}
        onCopy={copyPlain}
      >
        {/* Fixed layout takes widths from the columns, not from the first row, which may span */}
        <colgroup>
          {mode === 'unified' ? (
            <>
              <col className="col-ln" />
              <col className="col-ln" />
              <col className="col-mark" />
              <col className="col-marker" />
              <col />
            </>
          ) : (
            <>
              <col className="col-ln" />
              <col className="col-mark" />
              <col className="col-marker" />
              <col />
              <col className="col-ln" />
              <col className="col-mark" />
              <col className="col-marker" />
              <col />
            </>
          )}
        </colgroup>
        <tbody>
          {mode === 'unified'
            ? rows.map((row) => (
                <UnifiedRow
                  key={row.key}
                  row={row}
                  gutter={gutter}
                  onExpand={expand}
                  flash={flash}
                  highlight={highlight}
                />
              ))
            : splitRows(rows).map((row) => (
                <SplitDiffRow
                  key={row.key}
                  row={row}
                  gutter={gutter}
                  onExpand={expand}
                  flash={flash}
                  highlight={highlight}
                />
              ))}
        </tbody>
      </table>
    </>
  )
}

/** A line's runs: a removed line's from the base, any other from the head, a context line's from the base failing that. */
function tokensOf(line: DiffLine, highlight: Highlight) {
  if (line.kind === 'REMOVED') return line.baseLine ? highlight.base?.get(line.baseLine) : undefined
  return (
    (line.headLine ? highlight.head?.get(line.headLine) : undefined) ??
    (line.kind === 'CONTEXT' && line.baseLine ? highlight.base?.get(line.baseLine) : undefined)
  )
}

const UNIFIED_COLUMNS = 5
const SPLIT_COLUMNS = 8

function zonesAt(zones: PlacedZones, slots: readonly string[]): ZoneItem[] {
  return slots.flatMap((slot) => zones.bySlot.get(slot) ?? [])
}

/** The table's gutter: the placed zones and marks, and the lines whose mark is open. */
interface Gutter {
  zones: PlacedZones
  peeks: ReadonlySet<string>
  peek: (key: string) => void
}

/** A line's marks, once each: a context line's two slots may hold the same annotation. */
function marksAt(zones: PlacedZones, slots: readonly string[]): ZoneItem[] {
  const byId = new Map<string, ZoneItem>()
  for (const slot of slots) {
    for (const item of zones.marks.get(slot) ?? []) if (!byId.has(item.id)) byId.set(item.id, item)
  }
  return [...byId.values()]
}

/** The gutter cell of a line: its mark, which opens the line's annotations as rows under it (§3.2). */
function MarkCell({
  items,
  gutter,
  peekKey,
  className,
}: {
  items: ZoneItem[]
  gutter: Gutter
  peekKey: string
  className?: string
}) {
  return (
    <td className={className ? `mark ${className}` : 'mark'}>
      <GutterMark
        items={items}
        open={gutter.peeks.has(peekKey)}
        onToggle={() => gutter.peek(peekKey)}
      />
    </td>
  )
}

/** The rows an open gutter mark shows under its line. */
function PeekRow({ items, columns }: { items: ZoneItem[]; columns: number }) {
  if (items.length === 0) return null
  return (
    <tr className="light-diff-peek">
      <td colSpan={columns}>
        <AnnotationRows items={items} label={markLabel(items)} />
      </td>
    </tr>
  )
}

function SharedRow({
  row,
  columns,
  onExpand,
}: {
  row: Extract<Row, { type: 'hunk' | 'collapsed' }>
  columns: number
  onExpand: (key: string) => void
}) {
  if (row.type === 'hunk') {
    return (
      <tr className="light-diff-hunk">
        <td colSpan={columns}>
          {row.hiddenBefore > 0 && (
            <span className="light-diff-gap">
              {row.hiddenBefore} unchanged {row.hiddenBefore === 1 ? 'line' : 'lines'}
            </span>
          )}
          <code>{row.header}</code>
        </td>
      </tr>
    )
  }
  return (
    <tr className="light-diff-collapsed">
      <td colSpan={columns}>
        <button type="button" onClick={() => onExpand(row.key)}>
          Show {row.count} unchanged {row.count === 1 ? 'line' : 'lines'}
        </button>
      </td>
    </tr>
  )
}

function ZoneRow({ items, columns }: { items: ZoneItem[]; columns: number }) {
  if (items.length === 0) return null
  return (
    <tr className="light-diff-zone">
      <td colSpan={columns}>
        <ZoneList items={items} />
      </td>
    </tr>
  )
}

function UnifiedRow({
  row,
  gutter,
  onExpand,
  flash,
  highlight,
}: {
  row: Row
  gutter: Gutter
  onExpand: (key: string) => void
  flash?: FlashTarget
  highlight: Highlight
}) {
  if (row.type !== 'line')
    return <SharedRow row={row} columns={UNIFIED_COLUMNS} onExpand={onExpand} />
  const { line } = row
  const kind = line.kind.toLowerCase()
  const marks = marksAt(gutter.zones, row.slots)
  return (
    <Fragment>
      <tr
        className={`light-diff-line ${kind}${flashes(line, flash) ? ' flash' : ''}`}
        key={flashes(line, flash) ? `flash-${flash?.nonce}` : 'line'}
      >
        <td className="ln">{line.kind === 'ADDED' ? '' : line.baseLine}</td>
        <td className="ln">{line.kind === 'REMOVED' ? '' : line.headLine}</td>
        <MarkCell items={marks} gutter={gutter} peekKey={row.key} />
        <td className="marker">{MARKERS[line.kind]}</td>
        <td className="code">
          <CodeText text={line.text} line={tokensOf(line, highlight)} />
        </td>
      </tr>
      {gutter.peeks.has(row.key) && <PeekRow items={marks} columns={UNIFIED_COLUMNS} />}
      <ZoneRow items={zonesAt(gutter.zones, row.slots)} columns={UNIFIED_COLUMNS} />
    </Fragment>
  )
}

function SplitDiffRow({
  row,
  gutter,
  onExpand,
  flash,
  highlight,
}: {
  row: SplitRow
  gutter: Gutter
  onExpand: (key: string) => void
  flash?: FlashTarget
  highlight: Highlight
}) {
  if (row.type !== 'pair')
    return <SharedRow row={row} columns={SPLIT_COLUMNS} onExpand={onExpand} />
  const { left, right } = row
  // The base side's marks on the left, the head side's on the right
  const leftMarks = left
    ? marksAt(
        gutter.zones,
        slotsOf(left).filter((s) => s.startsWith('BASE:')),
      )
    : []
  const rightMarks = right
    ? marksAt(
        gutter.zones,
        slotsOf(right).filter((s) => s.startsWith('HEAD:')),
      )
    : []
  const leftKey = `${row.key}:l`
  const rightKey = `${row.key}:r`
  const peeked = [
    ...(gutter.peeks.has(leftKey) ? leftMarks : []),
    ...(gutter.peeks.has(rightKey) ? rightMarks : []),
  ]
  return (
    <Fragment>
      <tr
        className={`light-diff-line${(left && flashes(left, flash)) || (right && flashes(right, flash)) ? ' flash' : ''}`}
      >
        <SplitCells
          line={left}
          side="left"
          highlight={highlight}
          mark={{ items: leftMarks, gutter, peekKey: leftKey }}
        />
        <SplitCells
          line={right}
          side="right"
          highlight={highlight}
          mark={{ items: rightMarks, gutter, peekKey: rightKey }}
        />
      </tr>
      <PeekRow items={peeked} columns={SPLIT_COLUMNS} />
      <ZoneRow items={zonesAt(gutter.zones, row.slots)} columns={SPLIT_COLUMNS} />
    </Fragment>
  )
}

function SplitCells({
  line,
  side,
  highlight,
  mark,
}: {
  line?: DiffLine
  side: 'left' | 'right'
  highlight: Highlight
  mark: { items: ZoneItem[]; gutter: Gutter; peekKey: string }
}) {
  if (!line) {
    return (
      <>
        <td className="ln empty" />
        <td className="mark empty" />
        <td className="marker empty" />
        <td className="code empty" />
      </>
    )
  }
  const kind = line.kind.toLowerCase()
  return (
    <>
      <td className={`ln ${kind}`}>{side === 'left' ? line.baseLine : line.headLine}</td>
      <MarkCell {...mark} className={kind} />
      <td className={`marker ${kind}`}>{MARKERS[line.kind]}</td>
      <td className={`code ${kind}`}>
        <CodeText text={line.text} line={tokensOf(line, highlight)} />
      </td>
    </>
  )
}
