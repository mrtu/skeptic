import { useCallback, useRef, useState } from 'react'
import { Button, EmptyState } from '../../ui'
import { ErrorMessage } from '../edits/ErrorMessage'
import { describePendingEdit, ORIGIN_LABELS, originOf } from '../edits/pending'
import { revealInvisible } from '../review/markdown'
import type { Finding, FindingEvent, RollbackApplied } from './api'
import { groupByJob, rollbacksByTarget } from './describe'
import { ActorLine, EventBody } from './Event'
import { EVENTS_PAGE, useFindingEvents } from './hooks'
import { notesOfFinding, NoteEvent } from './notes'
import { RollbackDialog } from './RollbackDialog'
import { useHeldAnnotationPage } from '../annotations'
import './history.css'

export interface TimelineProps {
  pr: number
  findingKey: string
  /** The finding as the page has it: "Revert to here" is offered only with it (a discarded draft has none). */
  finding?: Finding
  onShowMessage?: (id: string) => void
  onShowEdit?: (id: string) => void
  /** Set when the app takes no edits: reverting is off, and this says why. */
  blocked?: string
  /** Events per page. */
  limit?: number
}

/** How long a line the time line jumped to stays marked. */
const FLASH_MS = 1500

/** Moves to an event of a time line: scrolls it into view, focuses it and marks it for a moment. */
export function useGoToEvent() {
  const list = useRef<HTMLDivElement>(null)
  const goTo = useCallback((id: string) => {
    const node = list.current?.querySelector<HTMLElement>(`[data-event-id="${CSS.escape(id)}"]`)
    if (!node) return
    node.scrollIntoView?.({ block: 'center' })
    node.focus()
    node.classList.add('hist-flash')
    setTimeout(() => node.classList.remove('hist-flash'), FLASH_MS)
  }, [])
  return { list, goTo }
}

/** What a rollback just did, in words: "2 pending edits added", "1 pending edit undone", or both. */
export function rollbackDoneText(added: number, undone: number): string {
  const edits = (n: number) => `${n} pending ${n === 1 ? 'edit' : 'edits'}`
  if (added > 0 && undone > 0) return `${edits(added)} added and ${undone} undone`
  if (undone > 0) return `${edits(undone)} undone`
  return `${edits(added)} added`
}

/** What a rollback just added, with its origin, and what it undid, until the time line is left. */
export function RollbackDone({
  applied,
  undone = 0,
}: {
  applied: RollbackApplied
  undone?: number
}) {
  const n = applied.edits.length
  return (
    <div className="hist-done" role="status">
      <p>
        Rollback requested: {rollbackDoneText(n, undone)}.
        {n > 0 ? ' Export them like any edit, or undo them.' : ''}
      </p>
      {n > 0 && (
        <ul aria-label="Edits the rollback added">
          {applied.edits.map((e) => (
            <li key={e.id}>
              {revealInvisible(describePendingEdit(e))}{' '}
              <span className="hist-origin" data-origin={originOf(e)}>
                {ORIGIN_LABELS[originOf(e)]}
              </span>
            </li>
          ))}
        </ul>
      )}
    </div>
  )
}

/**
 * A finding's history (THR §4.3): its events newest first, grouped by job, each with who acted (the Skeptic mark for
 * the agent, the person for the user, a gear for Skeptic, a warning for an unattributed change), the operation in
 * words, the change as a field diff, the reason, the head and links to the job, the message and the edit. "Revert to
 * here" on the events that changed the finding's state opens the rollback's preview. Older events load on demand.
 */
export function Timeline({
  pr,
  findingKey,
  finding,
  onShowMessage,
  onShowEdit,
  blocked,
  limit = EVENTS_PAGE,
}: TimelineProps) {
  const events = useFindingEvents(findingKey, limit)
  const page = useHeldAnnotationPage(pr)
  const { list, goTo } = useGoToEvent()
  const [target, setTarget] = useState<FindingEvent>()
  const [applied, setApplied] = useState<{ applied: RollbackApplied; undone: number }>()

  if (events.isError && !events.data) return <ErrorMessage error={events.error} />
  if (!events.data) {
    return (
      <p className="hist-empty" aria-busy="true">
        Loading the history…
      </p>
    )
  }
  const all = events.data.pages.flat()
  if (all.length === 0) {
    return (
      <EmptyState title="No history yet" compact icon="history">
        Every change to this finding, and who made it, is recorded here from now on.
      </EmptyState>
    )
  }
  const reverted = rollbacksByTarget(all)
  const groups = groupByJob(all)

  return (
    <div className="hist-timeline" ref={list}>
      {applied && <RollbackDone applied={applied.applied} undone={applied.undone} />}
      {blocked !== undefined && finding && <p className="hist-note">{blocked}</p>}
      <ol className="hist-groups" aria-label="Timeline">
        {groups.map((group) => (
          <li
            key={group.events[0].id}
            className="hist-group"
            data-job={group.job}
            data-actor={group.actor.kind}
          >
            <div className="hist-group-head">
              <ActorLine actor={group.actor} job={group.job} />
            </div>
            <ol className="hist-events">
              {group.events.map((event) => (
                <li
                  key={event.id}
                  className="hist-event"
                  data-event-id={event.id}
                  data-operation={event.operation}
                  tabIndex={-1}
                >
                  <EventBody
                    event={event}
                    onShowMessage={onShowMessage}
                    onShowEdit={onShowEdit}
                    onGoToEvent={goTo}
                    revertedBy={reverted.get(event.id)}
                    {...(finding ? { onRevert: setTarget } : {})}
                    revertBlocked={blocked}
                  />
                </li>
              ))}
              {/* The notes the same run left on this finding's flow (REF-5) */}
              {group.job &&
                notesOfFinding(page, findingKey, new Set([group.job])).map((note) => (
                  <li
                    key={note.id}
                    className="hist-event"
                    data-annotation={note.id}
                    data-kind={note.kind}
                    tabIndex={-1}
                  >
                    <NoteEvent note={note} />
                  </li>
                ))}
            </ol>
          </li>
        ))}
      </ol>
      {events.hasNextPage && (
        <div className="hist-more">
          <Button
            size="sm"
            onClick={() => void events.fetchNextPage()}
            disabled={events.isFetchingNextPage}
          >
            {events.isFetchingNextPage ? 'Loading older events…' : 'Load older'}
          </Button>
        </div>
      )}
      {events.isFetchNextPageError && <ErrorMessage error={events.error} />}
      {finding && (
        <RollbackDialog
          pr={pr}
          finding={finding}
          target={target}
          onClose={() => setTarget(undefined)}
          onApplied={(done, undone) => setApplied({ applied: done, undone })}
        />
      )}
    </div>
  )
}
