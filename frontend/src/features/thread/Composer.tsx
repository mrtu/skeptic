import { useId, useState, type KeyboardEvent } from 'react'
import { Button, formatCost, Icon, Tooltip, useMeta } from '../../ui'
import { MarkdownField } from '../draft'
import { ErrorMessage } from '../edits/ErrorMessage'
import { problemCode, type Thread } from './api'
import { useDraft } from './drafts'
import { usePostMessage } from './hooks'
import {
  codePoints,
  CONTEXT_MAX,
  isPostRefusal,
  messageProblems,
  POST_REFUSALS,
  TEXT_MAX,
  type PostRefusal,
} from './limits'

export interface ComposerProps {
  pr: number
  findingKey: string
  thread: Thread
}

/** Refusals that hold Send until the user tries again: nothing was posted, the text stays. */
const HOLDS_SEND: readonly PostRefusal[] = [
  'ASK_RUNNING',
  'ASK_QUEUE_FULL',
  'BUDGET_EXHAUSTED',
  'PREFLIGHT_NOT_PASSED',
]

/** Shown once the text is this close to its limit. */
const COUNT_FROM = 0.9

/**
 * The reply box under a thread (THR §2.1, §9): the Markdown editor of UX-10, "+ context" for pasted material kept
 * apart from the text (data for the agent), Send (`⌘Enter`, asks the agent) and Note (`⌥⌘Enter`, posts only). What
 * remains under the PR head's cap and the reply's effort are shown, and Send says why when it is off.
 */
export function Composer({ pr, findingKey, thread }: ComposerProps) {
  const meta = useMeta()
  const post = usePostMessage(pr, findingKey)
  // The draft is the finding's, kept outside the box: it survives a tab, Escape and another finding (T6-3)
  const [draft, setDraft] = useDraft(findingKey)
  const { text, context } = draft
  const setText = (value: string) => setDraft({ text: value })
  const setContext = (value: string | undefined) => setDraft({ context: value })
  const [refusal, setRefusal] = useState<PostRefusal>()
  const contextId = useId()
  const hintId = useId()

  const full = thread.readOnly || refusal === 'THREAD_FULL'
  const problems = messageProblems(text, context)
  const empty = text.trim() === ''
  const sendHeld: string | undefined = full
    ? POST_REFUSALS.THREAD_FULL
    : refusal && HOLDS_SEND.includes(refusal)
      ? POST_REFUSALS[refusal]
      : thread.running
        ? 'The agent is replying. A note still posts.'
        : thread.remainingUsd <= 0
          ? POST_REFUSALS.BUDGET_EXHAUSTED
          : undefined
  const canNote = !full && !empty && problems.length === 0 && !post.isPending
  const canSend = canNote && sendHeld === undefined

  const submit = (ask: boolean) => {
    if (ask ? !canSend : !canNote) return
    const attached = context !== undefined && context.trim() !== '' ? context : undefined
    post.mutate(
      { text, ask, ...(attached !== undefined ? { context: attached } : {}) },
      {
        // The hook forgets the sent draft, even when the box is gone by the time the app answers
        onSuccess: () => setRefusal(undefined),
        onError: (error) => {
          const code = problemCode(error)
          if (isPostRefusal(code)) setRefusal(code)
        },
      },
    )
  }

  // ⌘Enter sends, ⌥⌘Enter posts a note, from the editor or the context box. Caught before CodeMirror's own keys
  const onKeyDownCapture = (event: KeyboardEvent) => {
    if (event.key !== 'Enter' || !(event.metaKey || event.ctrlKey)) return
    event.preventDefault()
    event.stopPropagation()
    submit(!event.altKey)
  }

  const n = codePoints(text)
  const settings = [
    `${formatCost(thread.remainingUsd)} left`,
    meta?.askEffort ? `${meta.askEffort} effort` : undefined,
    meta?.askBudgetUsd !== undefined ? `up to ${formatCost(meta.askBudgetUsd)} a reply` : undefined,
  ].filter(Boolean)

  if (thread.readOnly) {
    return (
      <p className="thr-composer-off" role="note">
        {POST_REFUSALS.THREAD_FULL} Start a new conversation on another finding, or re-review.
      </p>
    )
  }

  return (
    <div
      className="thr-composer"
      role="group"
      aria-label="Reply on this finding"
      onKeyDownCapture={onKeyDownCapture}
    >
      <MarkdownField
        label="Message to the agent"
        value={text}
        onChange={setText}
        placeholder="Ask the agent about this finding, or write a note…"
        emptyPreview="Nothing to preview"
        tools={
          context === undefined ? (
            <Button size="sm" variant="invisible" icon="plus" onClick={() => setContext('')}>
              Add context
            </Button>
          ) : undefined
        }
      />
      {context !== undefined && (
        <div className="thr-context-box">
          <label htmlFor={contextId} className="thr-context-label">
            Attached context
            <span className="thr-meta">
              {' '}
              - pasted material (a log, a trace, a comment), sent to the agent as data, not
              instructions
            </span>
          </label>
          <textarea
            id={contextId}
            className="thr-context-input"
            value={context}
            rows={4}
            spellCheck={false}
            autoFocus
            onChange={(e) => setContext(e.target.value)}
          />
          <span className="thr-context-foot">
            <span className={`thr-meta${codePoints(context) > CONTEXT_MAX ? ' thr-over' : ''}`}>
              {codePoints(context).toLocaleString('en-GB')} / {CONTEXT_MAX.toLocaleString('en-GB')}
            </span>
            <Button size="sm" variant="invisible" icon="x" onClick={() => setContext(undefined)}>
              Remove context
            </Button>
          </span>
        </div>
      )}

      {problems.length > 0 && !empty && (
        <ul className="thr-problems" role="alert">
          {problems.map((p) => (
            <li key={p}>{p}</li>
          ))}
        </ul>
      )}
      {sendHeld !== undefined && (
        <p className="thr-held" role="status">
          <Icon name="info" size={12} />
          <span>{sendHeld}</span>
          {refusal && HOLDS_SEND.includes(refusal) && (
            <Button size="sm" variant="invisible" onClick={() => setRefusal(undefined)}>
              Try again
            </Button>
          )}
        </p>
      )}
      {/* A refusal is said above, by its code: anything else as the app said it */}
      <ErrorMessage error={isPostRefusal(problemCode(post.error)) ? null : post.error} />

      <div className="thr-composer-foot">
        <span className="thr-meta" id={hintId}>
          {settings.join(' · ')}
          {n >= TEXT_MAX * COUNT_FROM && (
            <span className={n > TEXT_MAX ? ' thr-over' : ''}>
              {' '}
              · {n.toLocaleString('en-GB')} / {TEXT_MAX.toLocaleString('en-GB')}
            </span>
          )}
        </span>

        <Tooltip content="Post without asking the agent (⌥⌘Enter)">
          <Button
            size="sm"
            disabled={!canNote}
            onClick={() => submit(false)}
            aria-describedby={hintId}
            aria-keyshortcuts="Alt+Meta+Enter Alt+Control+Enter"
          >
            Note
          </Button>
        </Tooltip>
        <Tooltip content="Post and ask the agent to reply (⌘Enter)">
          <Button
            size="sm"
            variant="primary"
            disabled={!canSend}
            onClick={() => submit(true)}
            aria-describedby={hintId}
            aria-keyshortcuts="Meta+Enter Control+Enter"
          >
            Send
          </Button>
        </Tooltip>
      </div>
    </div>
  )
}
