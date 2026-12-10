import { Fragment, useMemo, useState } from 'react'
import { Button } from '../../../ui'
import { splitRows, unifiedRows, type Row, type SplitRow } from '../model/rows'
import type { PlacedZones, ZoneItem } from '../model/zones'
import type { DiffLine, DiffMode, Hunk } from '../types'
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

/**
 * The plain stacked diff (S2 option B): line numbers, markers and text, no syntax highlighting and no
 * editor. Zones sit under their anchored lines. Diff text is only ever a text node. A diff with more
 * changed lines than the limit (a lock file, generated code) is not rendered until asked, as on GitHub.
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

function DiffTable({ hunks, zones, mode, flash }: Omit<LightDiffProps, 'lineLimit'>) {
  const [expanded, setExpanded] = useState<ReadonlySet<string>>(() => new Set())
  const occupied = useMemo(() => new Set(zones.bySlot.keys()), [zones])
  const rows = useMemo(() => unifiedRows(hunks, occupied, expanded), [hunks, occupied, expanded])
  const expand = (key: string) => setExpanded((current) => new Set(current).add(key))

  return (
    <table className={`light-diff light-diff-${mode}`}>
      {/* Fixed layout takes widths from the columns, not from the first row, which may span */}
      <colgroup>
        {mode === 'unified' ? (
          <>
            <col className="col-ln" />
            <col className="col-ln" />
            <col className="col-marker" />
            <col />
          </>
        ) : (
          <>
            <col className="col-ln" />
            <col className="col-marker" />
            <col />
            <col className="col-ln" />
            <col className="col-marker" />
            <col />
          </>
        )}
      </colgroup>
      <tbody>
        {mode === 'unified'
          ? rows.map((row) => (
              <UnifiedRow key={row.key} row={row} zones={zones} onExpand={expand} flash={flash} />
            ))
          : splitRows(rows).map((row) => (
              <SplitDiffRow key={row.key} row={row} zones={zones} onExpand={expand} flash={flash} />
            ))}
      </tbody>
    </table>
  )
}

const UNIFIED_COLUMNS = 4
const SPLIT_COLUMNS = 6

function zonesAt(zones: PlacedZones, slots: readonly string[]): ZoneItem[] {
  return slots.flatMap((slot) => zones.bySlot.get(slot) ?? [])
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
  zones,
  onExpand,
  flash,
}: {
  row: Row
  zones: PlacedZones
  onExpand: (key: string) => void
  flash?: FlashTarget
}) {
  if (row.type !== 'line')
    return <SharedRow row={row} columns={UNIFIED_COLUMNS} onExpand={onExpand} />
  const { line } = row
  const kind = line.kind.toLowerCase()
  return (
    <Fragment>
      <tr
        className={`light-diff-line ${kind}${flashes(line, flash) ? ' flash' : ''}`}
        key={flashes(line, flash) ? `flash-${flash?.nonce}` : 'line'}
      >
        <td className="ln">{line.kind === 'ADDED' ? '' : line.baseLine}</td>
        <td className="ln">{line.kind === 'REMOVED' ? '' : line.headLine}</td>
        <td className="marker">{MARKERS[line.kind]}</td>
        <td className="code">{line.text}</td>
      </tr>
      <ZoneRow items={zonesAt(zones, row.slots)} columns={UNIFIED_COLUMNS} />
    </Fragment>
  )
}

function SplitDiffRow({
  row,
  zones,
  onExpand,
  flash,
}: {
  row: SplitRow
  zones: PlacedZones
  onExpand: (key: string) => void
  flash?: FlashTarget
}) {
  if (row.type !== 'pair')
    return <SharedRow row={row} columns={SPLIT_COLUMNS} onExpand={onExpand} />
  const { left, right } = row
  return (
    <Fragment>
      <tr
        className={`light-diff-line${(left && flashes(left, flash)) || (right && flashes(right, flash)) ? ' flash' : ''}`}
      >
        <SplitCells line={left} side="left" />
        <SplitCells line={right} side="right" />
      </tr>
      <ZoneRow items={zonesAt(zones, row.slots)} columns={SPLIT_COLUMNS} />
    </Fragment>
  )
}

function SplitCells({ line, side }: { line?: DiffLine; side: 'left' | 'right' }) {
  if (!line) {
    return (
      <>
        <td className="ln empty" />
        <td className="marker empty" />
        <td className="code empty" />
      </>
    )
  }
  const kind = line.kind.toLowerCase()
  return (
    <>
      <td className={`ln ${kind}`}>{side === 'left' ? line.baseLine : line.headLine}</td>
      <td className={`marker ${kind}`}>{MARKERS[line.kind]}</td>
      <td className={`code ${kind}`}>{line.text}</td>
    </>
  )
}
