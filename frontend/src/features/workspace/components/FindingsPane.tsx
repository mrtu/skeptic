import { useEffect, useRef, useState, type ReactNode } from 'react'
import type { components } from '../../../api/schema'
import {
  Button,
  EmptyState,
  Icon,
  isTextTarget,
  Kbd,
  Sha,
  SkepticMark,
  useShortcut,
} from '../../../ui'
import { HINT_LABELS } from '../../diff/components/ZoneList'
import { FindingActions } from '../../edits'
import { FindingPanel } from '../../review/components'
import { revealBidi } from '../../review/markdown'
import { describeThread, FindingDetail, FindingRows, useReplyEnds } from '../../thread'

type Schemas = components['schemas']
type Finding = Schemas['Finding']
type Hint = Schemas['Hint']
type ReviewThread = Schemas['ReviewThread']
type Anchor = Schemas['Anchor']

/**
 * The review shown is not the latest head's (UX §1.4): it was made at `sha`, and with `previous` it is the previous
 * run, shown dimmed while a new one runs.
 */
export interface ReviewAt {
  sha: string
  previous?: boolean
}

/** "at a1b2c3d", or "previous run, at a1b2c3d", after a title. */
export function ReviewAtLabel({ at, what }: { at: ReviewAt; what: string }) {
  return (
    <span
      className={`review-at${at.previous ? ' review-at-previous' : ''}`}
      data-review-at={at.sha}
    >
      <span className="sk-visually-hidden">{what} </span>
      {at.previous ? 'previous run, ' : ''}at <Sha sha={at.sha} />
    </span>
  )
}

/** Why a finding could not be shown in the diff, said in its detail. */
export interface MissedJump {
  key: string
  reason: 'no-anchor' | 'not-in-diff' | 'not-shown'
  /** The anchor at the head of a file the PR does not change: it can open read-only. */
  anchor?: Anchor
}

export interface FindingsPaneProps {
  pr: number
  findings: readonly Finding[]
  findingsError: boolean
  hints: readonly Hint[]
  threads: readonly ReviewThread[]
  selectedKey?: string
  onSelect: (key: string) => void
  onAnchor: (finding: Finding, anchor: Anchor, index: number) => void
  onHint: (hint: Hint) => void
  onThread: (thread: ReviewThread) => void
  onOpenUnchanged: (anchor: Anchor) => void
  missed?: MissedJump
  /** Set when the app takes no edits: says why. */
  editsBlocked?: string
  /** The add-finding form or the line picker, above the list. */
  adding?: ReactNode
  onAdd?: () => void
  /** The findings are from an older head, or the previous run's. */
  reviewAt?: ReviewAt
  /** The opened finding's Timeline tab (THR-7). */
  timeline?: (finding: Finding) => { count?: number; content: ReactNode }
}

/** The shortcut scope of the Findings tab: `o` opens the selected finding, Escape goes back to the list. */
export const FINDINGS_SCOPE = 'Findings'

function MissedNotice({
  missed,
  onOpenUnchanged,
}: {
  missed: MissedJump
  onOpenUnchanged: (anchor: Anchor) => void
}) {
  return (
    <div className="finding-missed" role="status">
      <Icon name="info" size={12} />
      <span>{MISSED_TEXT[missed.reason]}</span>
      {missed.anchor && (
        <Button size="sm" variant="invisible" onClick={() => onOpenUnchanged(missed.anchor!)}>
          Open the file
        </Button>
      )}
    </div>
  )
}

const MISSED_TEXT: Record<MissedJump['reason'], string> = {
  'no-anchor': 'This finding has no anchor, so it has no place in the diff.',
  'not-in-diff': 'Its lines are in a file this PR does not change, so they are not in this diff.',
  'not-shown': 'Its lines could not be shown in this diff.',
}

/** The first line of a comment, as plain text for a one-line preview. */
function preview(body: string): string {
  const line = body
    .split('\n')
    .map((l) => l.trim())
    .find((l) => l !== '' && !l.startsWith('<'))
  return revealBidi(line ?? '')
}

/**
 * The right pane's Findings tab (UX §1.1): findings by severity, the selected one open with its panel and actions,
 * then the hints and the GitHub threads. A click on a finding, hint or thread takes the diff to its lines (P9).
 */
export function FindingsPane({
  pr,
  findings,
  findingsError,
  hints,
  threads,
  selectedKey,
  onSelect,
  onAnchor,
  onHint,
  onThread,
  onOpenUnchanged,
  missed,
  editsBlocked,
  adding,
  onAdd,
  reviewAt,
  timeline,
}: FindingsPaneProps) {
  // The selected finding, opened with its thread (THR §9). It follows the selection (`n`, `p`, a zone in the diff),
  // and `FindingDetail` starts over for each finding, so nothing typed for one is sent to another (T6-1)
  const [opened, setOpened] = useState(false)
  // A reply that ends while its thread is closed still updates the list's counts and dots (T6-6)
  useReplyEnds(
    pr,
    findings.map((f) => f.key),
  )
  const selected = findings.find((f) => f.key === selectedKey)
  const open = opened && selected !== undefined
  const pane = useRef<HTMLDivElement>(null)
  const wasOpen = useRef(open)
  useEffect(() => {
    if (open === wasOpen.current) return
    wasOpen.current = open
    // Focus moves with the view: into the detail, and back to the finding's row
    const target = open
      ? pane.current?.querySelector<HTMLElement>('.thr-detail-bar button')
      : pane.current?.querySelector<HTMLElement>('.finding-row.selected .finding-row-button')
    target?.focus()
  }, [open])
  const openFinding = (key: string) => {
    if (key !== selectedKey) onSelect(key)
    setOpened(true)
  }
  useShortcut('o', () => setOpened(true), {
    scope: FINDINGS_SCOPE,
    description: 'Open the selected finding with its thread',
    enabled: selected !== undefined && !open,
  })
  useShortcut(
    'escape',
    (event) => {
      // In the reply box, the first Escape leaves it and the second goes back to the list
      if (isTextTarget(event.target) && event.target instanceof HTMLElement) {
        event.target.blur()
        pane.current?.querySelector<HTMLElement>('.thr-detail-bar button')?.focus()
        return
      }
      setOpened(false)
    },
    { scope: FINDINGS_SCOPE, description: 'Back to all findings', enabled: open },
  )

  if (open) {
    return (
      <div className="findings-pane" ref={pane} data-dimmed={reviewAt?.previous || undefined}>
        <FindingDetail
          pr={pr}
          finding={selected}
          onBack={() => setOpened(false)}
          onAnchor={(anchor, index) => onAnchor(selected, anchor, index)}
          blocked={editsBlocked}
          timeline={timeline?.(selected)}
          notice={
            missed?.key === selected.key ? (
              <MissedNotice missed={missed} onOpenUnchanged={onOpenUnchanged} />
            ) : undefined
          }
        />
      </div>
    )
  }

  return (
    <div className="findings-pane" ref={pane} data-dimmed={reviewAt?.previous || undefined}>
      <div className="pane-toolbar">
        <h2 className="pane-title">Findings</h2>
        {reviewAt && <ReviewAtLabel at={reviewAt} what="Findings" />}
        <span className="pane-toolbar-spacer" />
        {onAdd && editsBlocked === undefined && (
          <Button size="sm" icon="plus" onClick={onAdd}>
            Add finding
          </Button>
        )}
      </div>
      {adding}
      {findingsError && (
        <p className="pane-error" role="alert">
          Could not load the findings
        </p>
      )}
      {!findingsError && findings.length === 0 && (
        <EmptyState title="No findings" compact icon="check-circle">
          The review of this PR found nothing, or there is no review yet.
        </EmptyState>
      )}
      <FindingRows
        findings={findings}
        selectedKey={selectedKey}
        onSelectFinding={onSelect}
        onOpenFinding={openFinding}
        renderDetail={(finding) => (
          <>
            {missed?.key === finding.key && (
              <MissedNotice missed={missed} onOpenUnchanged={onOpenUnchanged} />
            )}
            <div className="finding-open">
              <Button size="sm" icon="comment-discussion" onClick={() => setOpened(true)}>
                {(finding.threadSize ?? 0) > 0 || (finding.proposals?.length ?? 0) > 0
                  ? `Open thread (${describeThread(finding)})`
                  : 'Ask the agent'}
              </Button>
              <Kbd keys="o" />
            </div>
            <FindingPanel
              finding={finding}
              showTitle={false}
              onAnchor={(anchor, index) => onAnchor(finding, anchor, index)}
            />
            <FindingActions pr={pr} finding={finding} blocked={editsBlocked} />
          </>
        )}
      />

      {hints.length > 0 && (
        <section className="pane-section" aria-label="Hints">
          <h3 className="pane-section-title">
            Hints <span className="sk-counter">{hints.length}</span>
          </h3>
          <ul className="pane-rows">
            {hints.map((hint) => (
              <li key={hint.id}>
                <button
                  type="button"
                  className="pane-row"
                  onClick={() => onHint(hint)}
                  disabled={!hint.anchor}
                >
                  <SkepticMark size={14} tooltip={false} />
                  <span className="pane-row-kind">{HINT_LABELS[hint.kind] ?? hint.kind}</span>
                  <span className="pane-row-text">{preview(hint.text)}</span>
                  {!hint.anchor && <span className="pane-row-meta">no anchor</span>}
                </button>
              </li>
            ))}
          </ul>
        </section>
      )}

      {threads.length > 0 && (
        <section className="pane-section" aria-label="GitHub threads">
          <h3 className="pane-section-title">
            GitHub threads <span className="sk-counter">{threads.length}</span>
          </h3>
          <ul className="pane-rows">
            {threads.map((thread) => {
              const first = thread.comments[0]
              return (
                <li key={thread.id}>
                  <button
                    type="button"
                    className={`pane-row${thread.resolved ? ' resolved' : ''}`}
                    onClick={() => onThread(thread)}
                  >
                    <Icon name="comment-discussion" size={14} />
                    <span className="pane-row-kind">{first ? revealBidi(first.author) : ''}</span>
                    <span className="pane-row-text">{first ? preview(first.body) : ''}</span>
                    <span className="pane-row-meta">
                      {thread.resolved
                        ? 'resolved'
                        : `${thread.comments.length} ${thread.comments.length === 1 ? 'comment' : 'comments'}`}
                    </span>
                  </button>
                </li>
              )
            })}
          </ul>
        </section>
      )}
    </div>
  )
}
