import { useRef, useState, type ReactNode } from 'react'
import {
  Badge,
  Button,
  Icon,
  Kbd,
  OriginMark,
  SeverityBadge,
  Sha,
  Tabs,
  type TabItem,
} from '../../ui'
import { FindingActions } from '../edits'
import { useFindingEvents } from '../history/hooks'
import { Timeline } from '../history/Timeline'
import { ErrorMessage } from '../edits/ErrorMessage'
import { describePendingEdit } from '../edits/pending'
import { FindingPanel, STATUS } from '../review/components'
import { revealBidi } from '../review/markdown'
import type { Anchor, Finding, Thread } from './api'
import { Composer } from './Composer'
import { useCurrentHead, useThread } from './hooks'
import { AnchorLink, ProposalCard } from './ProposalCard'
import { closedLabel, summary, type EvidenceAnchor } from './proposal'
import { ThreadView } from './ThreadView'
import './thread.css'

export type DetailTab = 'thread' | 'proposals' | 'timeline'

export interface FindingDetailProps {
  pr: number
  finding: Finding
  /** Back to the list ("All findings", Escape). */
  onBack: () => void
  /** Opens one of the finding's anchors, or an anchor a proposal names, in the diff. */
  onAnchor?: (anchor: Anchor, index: number) => void
  /** Set when the app takes no edits: proposals cannot be accepted, and this says why. */
  blocked?: string
  /** The Timeline tab's content and count, in place of the finding's own history (THR-7). */
  timeline?: { count?: number; content: ReactNode }
  /** The tab shown first: the thread unless set (the Activity view opens the timeline). */
  initialTab?: DetailTab
  /** Where "back" goes, in words: "All findings" unless set. */
  backLabel?: string
  /** Shown above the tabs: why the finding could not be shown in the diff. */
  notice?: ReactNode
  /** For tests: how often the thread is read again while a reply runs. */
  pollMs?: number
}

function primaryOf(finding: Finding): { anchor: Anchor; index: number } | undefined {
  const index = finding.anchors.findIndex((a) => a.role === 'PRIMARY')
  const at = index >= 0 ? index : finding.anchors.length > 0 ? 0 : -1
  return at >= 0 ? { anchor: finding.anchors[at], index: at } : undefined
}

/** An anchor a proposal names, as the diff takes it: its index when it is one of the finding's own. */
function asAnchor(finding: Finding, anchor: EvidenceAnchor): { anchor: Anchor; index: number } {
  const index = finding.anchors.findIndex(
    (a) =>
      a.path === anchor.path &&
      a.side === anchor.side &&
      a.lines.start === anchor.lines.start &&
      a.lines.end === anchor.lines.end,
  )
  if (index >= 0) return { anchor: finding.anchors[index], index }
  return { anchor: { ...anchor, role: 'RELATED', derived: false }, index: -1 }
}

/** The agent's proposals that are no longer waiting: accepted (pending or exported), rejected or lapsed. */
function Decided({ finding }: { finding: Finding }) {
  const accepted = finding.pendingEdits.filter((e) => e.origin === 'AGENT_PROPOSAL')
  const closed = (finding.closedEdits ?? []).filter((e) => e.origin === 'AGENT_PROPOSAL')
  if (accepted.length === 0 && closed.length === 0) return null
  return (
    <section className="thr-decided-list" aria-label="Decided proposals">
      <h3 className="thr-section-title">Decided</h3>
      <ul>
        {accepted.map((e) => (
          <li key={e.id}>
            <span className="thr-decided-state">Accepted, pending export</span> {summary(e)}
          </li>
        ))}
        {closed.map((e) => (
          <li key={e.id}>
            <span className="thr-decided-state">{closedLabel(e)}</span> {describePendingEdit(e)}
            {e.rejectReason && <span className="thr-meta"> - {revealBidi(e.rejectReason)}</span>}
          </li>
        ))}
      </ul>
    </section>
  )
}

function Proposals({
  pr,
  finding,
  thread,
  onAnchor,
  onShowMessage,
  blocked,
}: {
  pr: number
  finding: Finding
  thread: Thread
  onAnchor: (anchor: EvidenceAnchor) => void
  onShowMessage: (id: string) => void
  blocked?: string
}) {
  return (
    <div className="thr-proposals">
      {thread.proposals.length === 0 ? (
        <p className="thr-empty">
          No proposal waiting. When the agent proposes a change in a reply, it waits here until you
          accept or reject it.
        </p>
      ) : (
        <ul className="thr-proposal-list" aria-label="Proposals waiting">
          {thread.proposals.map((p) => (
            <li key={p.id}>
              <ProposalCard
                pr={pr}
                finding={finding}
                proposal={p}
                onAnchor={onAnchor}
                onShowMessage={onShowMessage}
                blocked={blocked}
              />
            </li>
          ))}
        </ul>
      )}
      <Decided finding={finding} />
    </div>
  )
}

/**
 * A finding in the Findings tab, opened (THR §9): its header with the anchor as a link into the diff, then the
 * conversation with the agent, the proposals waiting and the timeline. Opened from the list with a click, Enter or
 * `o`, closed with Escape or "All findings".
 *
 * Keyed by the finding: when the selection moves (`n`, `p`, a zone in the diff, Back), everything typed or opened
 * here (an edit form, a void reason, a reject reason, the rollback dialog, the tab) starts over for the new finding
 * and never acts on it with the old one's state (wave THR review, T6-1, T7-1). The reply's draft is kept per finding.
 */
export function FindingDetail(props: FindingDetailProps) {
  return <OneFinding key={props.finding.key} {...props} />
}

function OneFinding({
  pr,
  finding,
  onBack,
  onAnchor,
  blocked,
  timeline,
  initialTab = 'thread',
  backLabel = 'All findings',
  notice,
  pollMs,
}: FindingDetailProps) {
  const thread = useThread(finding.key, pollMs)
  const head = useCurrentHead(pr)
  const events = useFindingEvents(finding.key)
  const [tab, setTab] = useState<DetailTab>(initialTab)
  const [textOpen, setTextOpen] = useState(false)
  const findingText = useRef<HTMLDetailsElement>(null)
  const [focusMessage, setFocusMessage] = useState<string>()
  const primary = primaryOf(finding)
  const edited = finding.pendingEdits.length > 0
  const olderHead =
    primary !== undefined && head !== undefined && primary.anchor.commit !== head
      ? primary.anchor.commit
      : undefined

  const openAnchor = (anchor: EvidenceAnchor) => {
    const { anchor: full, index } = asAnchor(finding, anchor)
    onAnchor?.(full, index)
  }
  const showMessage = (id: string) => {
    setTab('thread')
    setFocusMessage(id)
  }
  /** An edit the timeline names: a proposal on the Proposals tab, any other with the finding's edits. */
  const showEdit = (id: string) => {
    const proposal =
      (thread.data?.proposals ?? finding.proposals ?? []).some((p) => p.id === id) ||
      [...finding.pendingEdits, ...(finding.closedEdits ?? [])].some(
        (e) => e.id === id && e.origin === 'AGENT_PROPOSAL',
      )
    if (proposal) {
      setTab('proposals')
      return
    }
    setTextOpen(true)
    setTimeout(() => findingText.current?.scrollIntoView?.({ block: 'start' }))
  }
  const loadedEvents = events.data?.pages.flat().length
  const eventCount = events.hasNextPage ? undefined : loadedEvents

  const messages = thread.data?.messages.length ?? finding.threadSize ?? 0
  const waiting = thread.data?.proposals.length ?? finding.proposals?.length ?? 0

  const body = (content: (data: Thread) => ReactNode) =>
    thread.data ? (
      content(thread.data)
    ) : thread.isError ? (
      <ErrorMessage error={thread.error} />
    ) : (
      <p className="thr-empty" aria-busy="true">
        Loading the thread…
      </p>
    )

  const tabs: TabItem[] = [
    {
      id: 'thread',
      label: 'Thread',
      count: messages,
      content: body((data) => (
        <>
          <ThreadView
            pr={pr}
            finding={finding}
            thread={data}
            head={head}
            onAnchor={openAnchor}
            blocked={blocked}
            focusMessage={focusMessage}
          />
          <Composer pr={pr} findingKey={finding.key} thread={data} />
        </>
      )),
    },
    {
      id: 'proposals',
      label: 'Proposals',
      count: waiting,
      content: body((data) => (
        <Proposals
          pr={pr}
          finding={finding}
          thread={data}
          onAnchor={openAnchor}
          onShowMessage={showMessage}
          blocked={blocked}
        />
      )),
    },
    {
      id: 'timeline',
      label: 'Timeline',
      ...(timeline
        ? timeline.count !== undefined
          ? { count: timeline.count }
          : {}
        : eventCount !== undefined
          ? { count: eventCount }
          : {}),
      content: timeline?.content ?? (
        <Timeline
          pr={pr}
          findingKey={finding.key}
          finding={finding}
          onShowMessage={showMessage}
          onShowEdit={showEdit}
          blocked={blocked}
        />
      ),
    },
  ]

  return (
    <section
      className="thr-detail"
      aria-label={`Finding ${finding.fileId ?? finding.title}`}
      data-finding-key={finding.key}
    >
      <div className="thr-detail-bar">
        <Button size="sm" variant="invisible" icon="arrow-left" onClick={onBack}>
          {backLabel}
        </Button>
        <span className="thr-meta thr-detail-esc">
          <Kbd keys="escape" />
        </span>
      </div>
      <header className="thr-detail-head">
        <div className="thr-detail-title-row">
          {finding.fileId && <span className="thr-detail-id">{revealBidi(finding.fileId)}</span>}
          <h2 className="thr-detail-title">{revealBidi(finding.title)}</h2>
        </div>
        <div className="thr-detail-meta">
          <SeverityBadge severity={finding.severity} />
          <Badge className={`status status-${finding.status.toLowerCase()}`}>
            {STATUS[finding.status]}
          </Badge>
          {primary && (
            <AnchorLink
              anchor={primary.anchor}
              {...(onAnchor ? { onAnchor: () => onAnchor(primary.anchor, primary.index) } : {})}
            />
          )}
          {olderHead && (
            <span className="thr-older-head">
              at <Sha sha={olderHead} />
              <span className="sk-visually-hidden"> (an older head)</span>
            </span>
          )}
          <span className="thr-authorship">
            <OriginMark origin={finding.origin} edited={edited} size={14} />
            <span className="thr-meta">
              {finding.origin === 'HUMAN' ? 'you' : 'Skeptic'}
              {edited && finding.origin !== 'HUMAN' ? ' · edited by you' : ''}
            </span>
          </span>
        </div>
      </header>
      {notice}
      <details
        className="thr-detail-finding"
        ref={findingText}
        open={textOpen}
        onToggle={(event) => setTextOpen(event.currentTarget.open)}
      >
        <summary>
          <Icon name="chevron-right" size={12} className="thr-chevron" />
          Finding text, anchors and edits
          {edited && (
            <span className="sk-counter" aria-label={`${finding.pendingEdits.length} pending`}>
              {finding.pendingEdits.length}
            </span>
          )}
        </summary>
        <FindingPanel finding={finding} showTitle={false} onAnchor={onAnchor} />
        <FindingActions pr={pr} finding={finding} blocked={blocked} />
      </details>
      <Tabs
        label="Finding"
        tabs={tabs}
        selected={tab}
        onSelect={(id) => setTab(id as DetailTab)}
        className="thr-tabs"
      />
    </section>
  )
}
