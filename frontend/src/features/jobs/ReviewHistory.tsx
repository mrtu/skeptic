import './jobs.css'
import { Link } from '@tanstack/react-router'
import { useEffect, useId, useLayoutEffect, useRef, useState, type CSSProperties } from 'react'
import { createPortal } from 'react-dom'
import {
  CountChips,
  formatCost,
  Icon,
  JobStatusBadge,
  RelativeTime,
  Sha,
  SkepticMark,
  Tooltip,
  useGithubUrl,
  VerdictBadge,
  type SeverityCounts,
} from '../../ui'
import { useReviewHistory, type ReviewRun } from './api'
import { modelAndEffort } from './format'

const KINDS: Record<ReviewRun['kind'], string> = {
  INITIAL: 'Review',
  RE_REVIEW: 'Re-review',
  HUMAN_PASS: 'Human pass',
  CARRY_FORWARD: 'Carried forward',
}

export function runKindLabel(kind: ReviewRun['kind']): string {
  return KINDS[kind]
}

/** "Re-review · opus · high · job 01JEX0ST · 44 turns": what the Last run tooltip says. */
export function describeRun(run: ReviewRun): string {
  const parts = [
    KINDS[run.kind],
    modelAndEffort(run.model, run.effort),
    run.job
      ? `job ${run.job}`
      : run.source === 'FILE_LOG'
        ? 'from the review file’s log'
        : undefined,
    run.turns !== undefined ? `${run.turns} turns` : undefined,
  ].filter(Boolean)
  return parts.join(' · ')
}

/** A FILE_LOG date is a day: shown as written, never as a time. */
function RunDate({ date }: { date: string }) {
  return /^\d{4}-\d{2}-\d{2}$/.test(date) ? (
    <time dateTime={date} className="sk-time">
      {date}
    </time>
  ) : (
    <RelativeTime date={date} />
  )
}

export interface ReviewHistoryPopoverProps {
  pr: number
  /** The trigger's content: the Last run summary. */
  children: React.ReactNode
  /** The trigger's tooltip. */
  tooltip: string
  label?: string
}

/** Where the panel goes: under the trigger, right-aligned to it, as viewport coordinates. */
function placeUnder(trigger: HTMLElement): CSSProperties {
  const rect = trigger.getBoundingClientRect()
  // Under the trigger, or as low as still fits its 360 px
  const top = Math.max(8, Math.min(rect.bottom + 4, window.innerHeight - 368))
  return {
    '--sk-popover-top': `${Math.round(top)}px`,
    '--sk-popover-right': `${Math.max(8, Math.round(window.innerWidth - rect.right))}px`,
  } as CSSProperties
}

/**
 * The Last run cell's popover (P1): the PR's review history from `/api/prs/{n}/reviews`, newest first. Opens on
 * click, closes on Escape, a click outside or a scroll, and gives focus back to its trigger. It is portalled to the
 * body, so the table's scroll box never clips it, and placed from the trigger's position (computed geometry).
 */
export function ReviewHistoryPopover({ pr, children, tooltip, label }: ReviewHistoryPopoverProps) {
  const [open, setOpen] = useState(false)
  const anchor = useRef<HTMLSpanElement>(null)
  const trigger = useRef<HTMLButtonElement>(null)
  const panel = useRef<HTMLDivElement>(null)
  const panelId = useId()
  const [place, setPlace] = useState<CSSProperties>({})

  useLayoutEffect(() => {
    if (open && trigger.current) setPlace(placeUnder(trigger.current))
  }, [open])

  useEffect(() => {
    if (!open) return
    panel.current?.focus()
    const outside = (event: Event) => {
      const target = event.target as Node
      if (anchor.current?.contains(target) || panel.current?.contains(target)) return
      setOpen(false)
    }
    const reposition = () => trigger.current && setPlace(placeUnder(trigger.current))
    document.addEventListener('pointerdown', outside)
    document.addEventListener('scroll', outside, true)
    window.addEventListener('resize', reposition)
    return () => {
      document.removeEventListener('pointerdown', outside)
      document.removeEventListener('scroll', outside, true)
      window.removeEventListener('resize', reposition)
    }
  }, [open])

  const close = () => {
    setOpen(false)
    trigger.current?.focus()
  }

  return (
    <span className="sk-popover-anchor" ref={anchor}>
      <Tooltip content={tooltip}>
        <button
          ref={trigger}
          type="button"
          className="sk-link-button"
          aria-expanded={open}
          aria-controls={open ? panelId : undefined}
          aria-label={label}
          onClick={() => setOpen((v) => !v)}
        >
          {children}
        </button>
      </Tooltip>
      {open &&
        createPortal(
          <div
            ref={panel}
            id={panelId}
            role="dialog"
            aria-label={`Review history of #${pr}`}
            className="sk-popover"
            style={place}
            tabIndex={-1}
            onKeyDown={(event) => {
              if (event.key === 'Escape') {
                event.stopPropagation()
                close()
              }
            }}
          >
            <ReviewHistoryList pr={pr} />
          </div>,
          document.body,
        )}
    </span>
  )
}

/** The review history as a compact list. Log and context text is untrusted: text nodes only. */
export function ReviewHistoryList({ pr }: { pr: number }) {
  const history = useReviewHistory(pr)
  const githubUrl = useGithubUrl()
  if (history.isLoading) return <p className="sk-popover-note">Loading the review history...</p>
  if (history.isError) return <p role="alert">{history.error.message}</p>
  const runs = history.data ?? []
  if (runs.length === 0) {
    return <p className="sk-popover-note">No reviews yet.</p>
  }
  return (
    <>
      <h3 className="sk-popover-title">
        Review history <span className="sk-counter">{runs.length}</span>
      </h3>
      <ol className="sk-history">
        {runs.map((run, i) => (
          <li key={`${run.job ?? run.date}-${i}`} className="sk-history-run">
            <div className="sk-history-line">
              {run.source === 'SKEPTIC' ? (
                <SkepticMark
                  size={14}
                  detail={{ job: run.job, model: run.model, date: run.date }}
                />
              ) : (
                <Tooltip content="From the review file’s log: a run outside Skeptic">
                  <span className="sk-history-source" tabIndex={0}>
                    <Icon name="file" size={14} label="Review file log" />
                  </span>
                </Tooltip>
              )}
              <span className="sk-history-kind">{KINDS[run.kind]}</span>
              <RunDate date={run.date} />
              {run.head && <Sha sha={run.head} githubUrl={githubUrl} />}
              {modelAndEffort(run.model, run.effort) && (
                <span className="sk-history-meta">{modelAndEffort(run.model, run.effort)}</span>
              )}
              {run.costUsd !== undefined && (
                <span className="sk-history-meta sk-num">{formatCost(run.costUsd)}</span>
              )}
              <span className="sk-history-spacer" />
              {run.verdict && <VerdictBadge kind={run.verdict.kind} text={run.verdict.text} />}
              {run.findings && <CountChips counts={run.findings as SeverityCounts} />}
              {run.status && run.status !== 'SUCCEEDED' && <JobStatusBadge status={run.status} />}
              {run.job && (
                <Link to="/jobs/$id" params={{ id: run.job }} className="sk-history-job">
                  job
                </Link>
              )}
            </div>
            {run.context && (
              <blockquote className="sk-history-context" aria-label="Context for this review">
                {run.context}
              </blockquote>
            )}
          </li>
        ))}
      </ol>
    </>
  )
}
