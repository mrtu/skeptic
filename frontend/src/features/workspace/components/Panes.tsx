import {
  useRef,
  type CSSProperties,
  type KeyboardEvent,
  type PointerEvent,
  type ReactNode,
} from 'react'
import { LEFT_RANGE, RIGHT_RANGE, clamp, type PaneLayout } from '../layout'
import '../workspace.css'

export interface PanesProps {
  layout: PaneLayout
  onLayout: (change: Partial<PaneLayout>) => void
  left: ReactNode
  leftLabel: string
  centre: ReactNode
  right: ReactNode
  rightLabel: string
  className?: string
}

/** The keyboard step of a separator, in px. */
const STEP = 16

/**
 * Three panes that fill the space they are given (UX §1.1): left and right resize with a drag handle or the arrow
 * keys on it, within their ranges, and collapse. The widths are computed geometry, so they are CSS variables set
 * from script, never a style sheet in the page.
 */
export function Panes({
  layout,
  onLayout,
  left,
  leftLabel,
  centre,
  right,
  rightLabel,
  className,
}: PanesProps) {
  const style = {
    '--ws-left': `${layout.left}px`,
    '--ws-right': `${layout.right}px`,
  } as CSSProperties
  const classes = [
    'ws-panes',
    layout.leftCollapsed ? 'ws-left-collapsed' : undefined,
    layout.rightCollapsed ? 'ws-right-collapsed' : undefined,
    className,
  ]
    .filter(Boolean)
    .join(' ')
  return (
    <div className={classes} style={style}>
      {!layout.leftCollapsed && (
        <>
          <aside className="ws-pane ws-pane-left" aria-label={leftLabel}>
            {left}
          </aside>
          <Separator
            label={`Resize the ${leftLabel.toLowerCase()} pane`}
            value={layout.left}
            range={LEFT_RANGE}
            direction={1}
            onChange={(left) => onLayout({ left })}
          />
        </>
      )}
      <div className="ws-pane ws-pane-centre">{centre}</div>
      {!layout.rightCollapsed && (
        <>
          <Separator
            label={`Resize the ${rightLabel.toLowerCase()} pane`}
            value={layout.right}
            range={RIGHT_RANGE}
            direction={-1}
            onChange={(right) => onLayout({ right })}
          />
          <aside className="ws-pane ws-pane-right" aria-label={rightLabel}>
            {right}
          </aside>
        </>
      )}
    </div>
  )
}

interface SeparatorProps {
  label: string
  value: number
  range: { min: number; max: number; initial: number }
  /** 1 when dragging right widens the pane (the left pane), -1 when it narrows it (the right pane). */
  direction: 1 | -1
  onChange: (value: number) => void
}

/** A WAI-ARIA window splitter: drag, arrows, Home and End, and a double click back to the default width. */
function Separator({ label, value, range, direction, onChange }: SeparatorProps) {
  const drag = useRef<{ x: number; start: number } | undefined>(undefined)

  const onKeyDown = (event: KeyboardEvent<HTMLDivElement>) => {
    const next = {
      ArrowLeft: value - STEP * direction,
      ArrowRight: value + STEP * direction,
      Home: range.min,
      End: range.max,
    }[event.key]
    if (next === undefined) return
    event.preventDefault()
    onChange(clamp(next, range))
  }

  const onPointerDown = (event: PointerEvent<HTMLDivElement>) => {
    if (event.button !== 0) return
    event.preventDefault()
    event.currentTarget.setPointerCapture?.(event.pointerId)
    drag.current = { x: event.clientX, start: value }
  }
  const onPointerMove = (event: PointerEvent<HTMLDivElement>) => {
    const from = drag.current
    if (!from) return
    onChange(clamp(from.start + (event.clientX - from.x) * direction, range))
  }
  const end = (event: PointerEvent<HTMLDivElement>) => {
    drag.current = undefined
    event.currentTarget.releasePointerCapture?.(event.pointerId)
  }

  return (
    <div
      role="separator"
      aria-orientation="vertical"
      aria-label={label}
      aria-valuemin={range.min}
      aria-valuemax={range.max}
      aria-valuenow={value}
      tabIndex={0}
      className="ws-separator"
      onKeyDown={onKeyDown}
      onPointerDown={onPointerDown}
      onPointerMove={onPointerMove}
      onPointerUp={end}
      onPointerCancel={end}
      onDoubleClick={() => onChange(range.initial)}
    />
  )
}
