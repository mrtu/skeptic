import { useEffect, useState } from 'react'
import { Tooltip } from './Tooltip'

const MINUTE = 60_000
const HOUR = 60 * MINUTE
const DAY = 24 * HOUR

const ABSOLUTE = new Intl.DateTimeFormat('en-GB', {
  day: 'numeric',
  month: 'short',
  year: 'numeric',
  hour: '2-digit',
  minute: '2-digit',
})

const DATE_ONLY = new Intl.DateTimeFormat('en-GB', { day: 'numeric', month: 'short' })
const DATE_YEAR = new Intl.DateTimeFormat('en-GB', {
  day: 'numeric',
  month: 'short',
  year: 'numeric',
})

function toDate(value: string | Date): Date {
  return value instanceof Date ? value : new Date(value)
}

/** "10 Dec 2026, 14:03". */
export function formatAbsolute(value: string | Date): string {
  const date = toDate(value)
  return Number.isNaN(date.getTime()) ? String(value) : ABSOLUTE.format(date)
}

/**
 * "just now", "5m", "2h", "3d", "2w", then the date ("12 Nov", with the year when it is not this year's). With
 * `suffix`, " ago" follows the short forms. A time ahead of `now` (clock skew) reads as "just now".
 */
export function formatRelative(value: string | Date, now: Date, suffix = true): string {
  const date = toDate(value)
  if (Number.isNaN(date.getTime())) return String(value)
  const elapsed = now.getTime() - date.getTime()
  const ago = suffix ? ' ago' : ''
  if (elapsed < MINUTE) return 'just now'
  if (elapsed < HOUR) return `${Math.floor(elapsed / MINUTE)}m${ago}`
  if (elapsed < DAY) return `${Math.floor(elapsed / HOUR)}h${ago}`
  if (elapsed < 7 * DAY) return `${Math.floor(elapsed / DAY)}d${ago}`
  if (elapsed < 30 * DAY) return `${Math.floor(elapsed / (7 * DAY))}w${ago}`
  return date.getFullYear() === now.getFullYear() ? DATE_ONLY.format(date) : DATE_YEAR.format(date)
}

/** Re-renders once a minute, so relative times stay true on a page left open. */
function useNow(fixed?: Date): Date {
  const [now, setNow] = useState(() => fixed ?? new Date())
  useEffect(() => {
    if (fixed) return
    const timer = window.setInterval(() => setNow(new Date()), MINUTE)
    return () => window.clearInterval(timer)
  }, [fixed])
  return fixed ?? now
}

export interface RelativeTimeProps {
  /** An ISO date-time or a `Date`. */
  date: string | Date
  /** For tests and stories. The current time otherwise. */
  now?: Date
  /** " ago" after the short forms, on by default. Off in tight table cells. */
  suffix?: boolean
  className?: string
}

/** A relative time with the absolute time in its tooltip (UX §1.2). */
export function RelativeTime({ date, now, suffix = true, className }: RelativeTimeProps) {
  const current = useNow(now)
  const parsed = toDate(date)
  const valid = !Number.isNaN(parsed.getTime())
  return (
    <Tooltip content={formatAbsolute(date)}>
      <time
        dateTime={valid ? parsed.toISOString() : undefined}
        className={['sk-time', className].filter(Boolean).join(' ')}
        tabIndex={0}
      >
        {formatRelative(date, current, suffix)}
      </time>
    </Tooltip>
  )
}
