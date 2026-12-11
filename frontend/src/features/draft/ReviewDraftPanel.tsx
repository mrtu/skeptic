import { linesText } from '../refs/label'
import { useMemo, useState } from 'react'
import type { components } from '../../api/schema'
import {
  Badge,
  Button,
  Dialog,
  EmptyState,
  ExternalLink,
  Icon,
  IconButton,
  OriginMark,
  pullUrl,
  Sha,
} from '../../ui'
import { usePrFiles } from '../diff/api'
import { SafeMarkdown, revealBidi } from '../review/markdown'
import { linesRef, usePrCommits } from '../refs'
import { AddComment, shownOrigin } from './AddComment'
import { DraftError, useDraft, useRegenerateDraft, useSaveDraft } from './api'
import { applyFix, needsLook, type CheckFix, type CheckItem } from './check'
import { CommentCard } from './CommentCard'
import { MarkdownField } from './editor/MarkdownEditor'
import {
  allAsOneComment,
  allAsOneHeadings,
  commentHeading,
  copyText,
  eventReminder,
} from './github'
import {
  addComment,
  byFileAndLine,
  changeCount,
  describeRegeneration,
  EVENTS,
  eventLabel,
  intoSummary,
  localChanges,
  lostComments,
  movedTo,
  reapply,
  regeneratePlan,
  removeComment,
  sameDraft,
  setBody,
  setCommentBody,
  updateComment,
  type DraftComment,
  type ReviewDraft,
} from './model'
import {
  checkParts,
  dangerCount,
  lookCount,
  PrePostCheck,
  type CheckedPart,
  type PartResult,
} from './PrePostCheck'
import { useDraftSession } from './session'
import './draft.css'

type Finding = components['schemas']['Finding']

export interface ReviewDraftPanelProps {
  pr: number
  /** The latest synced head: an outdated draft moves there. */
  latestHead?: string
  /** The PR's findings, to offer the ones in the summary as line comments. */
  findings: readonly Finding[]
  githubUrl?: string
}

const BODY = 'body'

interface CheckRequest {
  title: string
  /** The parts the check reads: 'all', or one comment's ID. */
  scope: 'all' | 'body' | string
  copyLabel: string
  text: (draft: ReviewDraft) => string
  after: string
  /** Text the copy adds around the parts, checked too but fixed only in its parts (U10-5). */
  added?: (draft: ReviewDraft) => CheckedPart
}

/** What a copy is checked against: its parts, and any text the copy adds, read-only. */
function checkFor(draft: ReviewDraft, request: CheckRequest): PartResult[] {
  const results = checkParts(partsOf(draft, request.scope))
  if (!request.added) return results
  const [added] = checkParts([request.added(draft)])
  return [...results, { ...added, items: added.items.map((i) => ({ ...i, fixes: [] })) }]
}

function partsOf(draft: ReviewDraft, scope: CheckRequest['scope']): CheckedPart[] {
  const body: CheckedPart = { id: BODY, name: 'Summary', text: draft.body }
  const comments = byFileAndLine(draft.comments).flatMap(([, list]) =>
    list.map((c) => ({ id: c.id, name: `${c.path}:${linesText(c.lines)}`, text: c.body })),
  )
  if (scope === 'all') return [body, ...comments]
  if (scope === BODY) return [body]
  return comments.filter((c) => c.id === scope)
}

/**
 * The Review tab (UX §5, L2): the GitHub review the user prepares here and posts by hand. The event, the summary and
 * the line comments, each with a Markdown editor and preview; save with the draft's version, regenerate the agent's
 * parts, move an outdated draft to the latest head; the pre-post check before every copy; copy and open on GitHub.
 * Skeptic never posts: nothing here calls any origin but the app's.
 */
export function ReviewDraftPanel({ pr, latestHead, findings, githubUrl }: ReviewDraftPanelProps) {
  const query = useDraft(pr)
  const { session, update, dirty } = useDraftSession(pr, query.data)

  if (!session) {
    if (query.isError) return <LoadError error={query.error} onRetry={() => void query.refetch()} />
    return <p className="draft-loading">Loading the review draft...</p>
  }
  return (
    <DraftEditor
      pr={pr}
      latestHead={latestHead}
      findings={findings}
      githubUrl={githubUrl}
      base={session.base}
      local={session.local}
      conflict={session.conflict}
      dirty={dirty}
      update={update}
    />
  )
}

function LoadError({ error, onRetry }: { error: Error; onRetry: () => void }) {
  const unavailable = error instanceof DraftError && error.diffUnavailable
  return (
    <EmptyState
      title={unavailable ? 'Git can’t give this PR’s diff right now' : 'Could not load the draft'}
      icon="alert"
      action={
        <Button size="sm" icon="sync" onClick={onRetry}>
          Try again
        </Button>
      }
    >
      {unavailable
        ? 'The draft’s comments are checked against the diff. Try again in a few minutes.'
        : error.message}
    </EmptyState>
  )
}

interface DraftEditorProps extends ReviewDraftPanelProps {
  base: ReviewDraft
  local: ReviewDraft
  conflict?: ReviewDraft
  dirty: boolean
  update: ReturnType<typeof useDraftSession>['update']
}

function DraftEditor({
  pr,
  latestHead,
  findings,
  githubUrl,
  base,
  local,
  conflict,
  dirty,
  update,
}: DraftEditorProps) {
  const save = useSaveDraft(pr)
  const regenerate = useRegenerateDraft(pr)
  const files = usePrFiles(pr, local.head)
  const commits = usePrCommits(pr)
  const [adding, setAdding] = useState(false)
  const [regenerating, setRegenerating] = useState(false)
  const [check, setCheck] = useState<CheckRequest>()
  const [notice, setNotice] = useState<{ text: string; tone: 'success' | 'neutral' }>()
  const [copyError, setCopyError] = useState<string>()

  const setLocal = (change: (draft: ReviewDraft) => ReviewDraft) =>
    update((was) => ({ ...was, local: change(was.local) }))

  // ---- Save, move, regenerate, and the 409 answer
  const failure = save.error ?? regenerate.error
  const saveError = failure instanceof DraftError && !failure.conflict ? failure : undefined
  // No answer at all, as when the app is stopped: the browser's error is no problem body (U10-7)
  const unanswered = failure && !(failure instanceof DraftError) ? failure : undefined

  const send = async (draft: ReviewDraft, success?: string) => {
    const from = local
    setNotice(undefined)
    try {
      const saved = await save.mutateAsync({ ...draft, version: base.version })
      update((was) => ({
        base: saved,
        local: sameDraft(was.local, from) ? saved : { ...was.local, version: saved.version },
      }))
      if (success) setNotice({ text: success, tone: 'success' })
    } catch (error) {
      if (error instanceof DraftError && error.conflict && error.current) {
        const current = error.current
        update((was) => ({ ...was, conflict: current }))
      }
    }
  }

  const runRegenerate = async () => {
    setRegenerating(false)
    setNotice(undefined)
    try {
      const result = await regenerate.mutateAsync(base.version)
      update(() => ({ base: result.draft, local: result.draft }))
      const { changed, kept } = describeRegeneration(result, base)
      setNotice({
        tone: 'neutral',
        text:
          changed.length === 0 && kept.length === 0
            ? 'Regenerated: the review gave the same draft.'
            : [
                changed.length > 0 ? `Rebuilt ${changed.join(', ')}.` : '',
                kept.length > 0 ? `Your edits kept ${kept.join(', ')} as you wrote them.` : '',
              ]
                .filter(Boolean)
                .join(' '),
      })
    } catch (error) {
      if (error instanceof DraftError && error.conflict && error.current) {
        const current = error.current
        update((was) => ({ ...was, conflict: current }))
      }
    }
  }

  const changes = useMemo(() => localChanges(base, local), [base, local])
  const lost = lostComments(local)
  const busy = save.isPending || regenerate.isPending

  // ---- Copy, after the check
  const results = useMemo(() => checkParts(partsOf(local, 'all')), [local])
  const looks = lookCount(results)
  const flaggedIn = (id: string) => needsLook(results.find((r) => r.id === id)?.items ?? []).length

  const copyNow = async (request: CheckRequest) => {
    setCopyError(undefined)
    try {
      await copyText(request.text(local))
      setNotice({ text: request.after, tone: 'success' })
      setCheck(undefined)
    } catch (error) {
      setCopyError(error instanceof Error ? error.message : 'The browser refused the copy')
    }
  }
  const copyChecked = (request: CheckRequest) => {
    const found = checkFor(local, request)
    if (found.every((r) => r.items.length === 0)) void copyNow(request)
    else setCheck(request)
  }

  const fix = (part: string, item: CheckItem, chosen: CheckFix) => {
    setLocal((draft) => {
      if (part === BODY) return setBody(draft, applyFix(draft.body, item, chosen), base)
      const comment = draft.comments.find((c) => c.id === part)
      return comment
        ? setCommentBody(draft, part, applyFix(comment.body, item, chosen), base)
        : draft
    })
  }

  const reviewRequest: CheckRequest = {
    title: 'Check the summary and comments, then copy the summary',
    scope: 'all',
    copyLabel: 'Copy summary',
    text: (draft) => draft.body,
    after: `Summary copied. Paste it in GitHub’s Review changes box. ${eventReminder(local)}.`,
  }
  const allRequest: CheckRequest = {
    title: 'Check the review, then copy it as one comment',
    scope: 'all',
    copyLabel: 'Copy all as one comment',
    text: allAsOneComment,
    added: (draft) => ({
      id: 'headings',
      name: 'The path:line headings the copy adds',
      text: allAsOneHeadings(draft),
    }),
    after: 'The review is copied as one comment, with a path:line heading for each line comment.',
  }
  const commentRequest = (comment: DraftComment): CheckRequest => ({
    title: `Check the comment on ${comment.path}:${linesText(comment.lines)}`,
    scope: comment.id,
    copyLabel: 'Copy comment',
    text: (draft) => draft.comments.find((c) => c.id === comment.id)?.body ?? '',
    after: `Comment copied. ${commentHeading(comment).replace(/\*\*|`/g, '')}: open the line on GitHub and paste it there.`,
  })

  // ---- Findings the summary carries, offered as line comments
  const offered = findings.filter(
    (f) =>
      (f.status === 'OPEN' || f.status === 'REGRESSED') &&
      !local.comments.some((c) => c.finding === f.key) &&
      f.anchors.some((a) => a.side === 'HEAD'),
  )

  const reviewPage = pullUrl(githubUrl, pr, true)
  const posted = local.comments.filter((c) => c.posted).length
  const groups = byFileAndLine(local.comments)
  const empty =
    local.generatedFrom === undefined && local.body.trim() === '' && local.comments.length === 0

  const checkResults = check ? checkFor(local, check) : []
  const checkDanger = dangerCount(checkResults)

  return (
    <div className="draft-pane">
      <div className="pane-toolbar draft-toolbar">
        <h2 className="sk-visually-hidden">GitHub review</h2>
        <span className="draft-state" role="status" data-dirty={dirty || undefined}>
          {busy
            ? 'Saving...'
            : dirty
              ? `${changeCount(changes)} unsaved ${changeCount(changes) === 1 ? 'change' : 'changes'}`
              : `Saved · v${base.version}`}
        </span>
        <span className="pane-toolbar-spacer" />
        {dirty && (
          <Button
            size="sm"
            variant="invisible"
            disabled={busy}
            onClick={() => update((was) => ({ ...was, local: was.base }))}
          >
            Discard
          </Button>
        )}
        <IconButton
          size="sm"
          icon="sync"
          label={
            dirty
              ? 'Regenerate the draft: save or discard your changes first'
              : 'Regenerate the draft'
          }
          disabled={busy || dirty || conflict !== undefined}
          onClick={() => setRegenerating(true)}
        />
        <Button
          size="sm"
          variant={dirty ? 'primary' : 'default'}
          disabled={busy || !dirty || conflict !== undefined}
          onClick={() => void send(local)}
        >
          Save
        </Button>
      </div>

      <div className="draft-alerts">
        {conflict && (
          <ConflictBanner
            base={base}
            local={local}
            theirs={conflict}
            onReapply={() =>
              update((was) => ({
                base: conflict,
                local: reapply(was.base, was.local, conflict),
              }))
            }
            onDiscard={() => update(() => ({ base: conflict, local: conflict }))}
          />
        )}

        {saveError && (
          <div role="alert" className="draft-error">
            <span>
              {saveError.diffUnavailable
                ? 'Git can’t give this PR’s diff right now, so the draft can’t be checked. Try again in a few minutes.'
                : saveError.message}
            </span>
            {saveError.errors.length > 0 && (
              <ul>
                {saveError.errors.map((e, i) => (
                  <li key={i}>{e}</li>
                ))}
              </ul>
            )}
          </div>
        )}
        {unanswered && (
          <div role="alert" className="draft-error">
            <span>
              The app did not answer, so nothing was saved. Your text is kept here: try again once
              the app runs.
            </span>
          </div>
        )}
        {notice && (
          <p role="status" className={`draft-notice draft-notice-${notice.tone}`}>
            {notice.text}
          </p>
        )}
      </div>

      <div className="draft-scroll">
        <p className="draft-intro">
          <Icon name="shield" size={14} />
          Skeptic never posts to GitHub. Prepare the review here, check it, then post it yourself.
        </p>

        {local.outdated && (
          <section className="draft-banner sk-tone-attention" aria-label="Outdated draft">
            <Icon name="alert" size={16} />
            <div className="draft-banner-text">
              <strong>
                Written for <Sha sha={local.head} />
                {latestHead ? (
                  <>
                    , the PR is now at <Sha sha={latestHead} />
                  </>
                ) : null}
              </strong>
              <span>
                {dirty
                  ? 'Save or discard your changes first: the move carries the saved draft.'
                  : lost.length > 0
                    ? `${lost.length} ${lost.length === 1 ? 'comment has' : 'comments have'} lost ${lost.length === 1 ? 'its' : 'their'} lines: move ${lost.length === 1 ? 'it' : 'them'} into the summary or delete ${lost.length === 1 ? 'it' : 'them'} first.`
                    : 'Moving carries each comment to its lines at the latest head.'}
              </span>
            </div>
            <Button
              size="sm"
              disabled={busy || dirty || lost.length > 0 || !latestHead || conflict !== undefined}
              onClick={() =>
                latestHead &&
                !dirty &&
                void send(movedTo(base, latestHead), 'Moved to the latest head.')
              }
            >
              Move to the latest head
            </Button>
          </section>
        )}

        {local.reviewChanged && (
          <section className="draft-banner sk-tone-accent" aria-label="Review changed">
            <Icon name="history" size={16} />
            <div className="draft-banner-text">
              <strong>The review changed since this draft was written</strong>
              <span>Regenerate takes the new review and keeps what you edited or wrote.</span>
            </div>
            <Button
              size="sm"
              icon="sync"
              disabled={busy || dirty || conflict !== undefined}
              onClick={() => setRegenerating(true)}
            >
              Regenerate
            </Button>
          </section>
        )}

        <section className="draft-section" aria-label="Event">
          <h3 className="draft-section-title">Event</h3>
          <div role="radiogroup" aria-label="Review event" className="draft-events">
            {EVENTS.map((event) => (
              <label
                key={event.id}
                className="draft-event"
                data-event={event.id}
                data-checked={local.event === event.id || undefined}
              >
                <input
                  type="radio"
                  name={`draft-event-${pr}`}
                  value={event.id}
                  checked={local.event === event.id}
                  onChange={() => setLocal((draft) => ({ ...draft, event: event.id }))}
                />
                {event.label}
              </label>
            ))}
          </div>
        </section>

        <section className="draft-section" aria-label="Summary">
          <h3 className="draft-section-title">
            <OriginMark origin={local.bodyOrigin} size={14} />
            Summary
            {flaggedIn(BODY) > 0 && (
              <Badge tone="attention" tooltip="The pre-post check flags the summary">
                {flaggedIn(BODY)} to check
              </Badge>
            )}
          </h3>
          {empty && (
            <p className="draft-empty">
              No promoted review to start from. Write a summary, or add line comments below.
            </p>
          )}
          <MarkdownField
            label="Review summary"
            value={local.body}
            onChange={(body) => setLocal((draft) => setBody(draft, body, base))}
            onSave={() => dirty && void send(local)}
            placeholder="The review's summary, as GitHub's Review changes box will take it"
          />
          {local.generatedBody !== undefined && local.generatedBody !== local.body && (
            <details className="draft-generated">
              <summary>The agent’s summary from the current review, which yours replaces</summary>
              <div className="draft-generated-body">
                <SafeMarkdown>{local.generatedBody}</SafeMarkdown>
              </div>
              <Button
                size="sm"
                onClick={() =>
                  setLocal((draft) => setBody(draft, draft.generatedBody ?? draft.body, base))
                }
              >
                Use the agent’s summary
              </Button>
            </details>
          )}
        </section>

        <section className="draft-section" aria-label="Line comments">
          <h3 className="draft-section-title">
            Line comments
            <span className="sk-counter">{local.comments.length}</span>
            {posted > 0 && <span className="draft-meta">{posted} posted</span>}
            <span className="draft-spacer" />
            {!adding && (
              <Button size="sm" icon="plus" onClick={() => setAdding(true)}>
                Add comment
              </Button>
            )}
          </h3>
          {adding && (
            <AddComment
              files={files.data ?? []}
              findings={offered}
              onAdd={(comment) => {
                setLocal((draft) => addComment(draft, comment))
                setAdding(false)
              }}
              onCancel={() => setAdding(false)}
            />
          )}
          {local.comments.length === 0 && !adding && (
            <p className="draft-empty">
              No line comments. Blockers and warnings become line comments, suggestions and nits
              stay in the summary. Add one from a finding or for any line.
            </p>
          )}
          {groups.map(([path, comments]) => (
            <div key={path} className="draft-file">
              <h4 className="draft-file-path">
                <Icon name="file" size={14} />
                <span>{revealBidi(path)}</span>
              </h4>
              <ul className="draft-comments">
                {comments.map((comment) => {
                  const at =
                    local.outdated && comment.anchorState !== undefined
                      ? comment.latestLines
                      : comment.lines
                  return (
                    <CommentCard
                      key={comment.id}
                      pr={pr}
                      comment={comment}
                      outdated={local.outdated === true}
                      githubUrl={githubUrl}
                      flagged={flaggedIn(comment.id)}
                      shownOrigin={shownOrigin(comment, findings)}
                      onBody={(body) =>
                        setLocal((draft) => setCommentBody(draft, comment.id, body, base))
                      }
                      onPosted={(value) =>
                        setLocal((draft) => updateComment(draft, comment.id, { posted: value }))
                      }
                      onDelete={() => setLocal((draft) => removeComment(draft, comment.id))}
                      onIntoSummary={() =>
                        setLocal((draft) => intoSummary(draft, comment.id, base))
                      }
                      onCopy={() => copyChecked(commentRequest(comment))}
                      codeRef={
                        at
                          ? linesRef(
                              commits,
                              comment.side,
                              comment.path,
                              at,
                              // Its latest lines are at the latest head, its own at the draft's
                              at === comment.lines ? local.head : commits.head,
                            )
                          : undefined
                      }
                      onSave={() => dirty && void send(local)}
                    />
                  )
                })}
              </ul>
            </div>
          ))}
        </section>
      </div>

      <div className="draft-post-bar" role="group" aria-label="Post on GitHub">
        <Button size="sm" icon="copy" variant="primary" onClick={() => copyChecked(reviewRequest)}>
          Copy review
        </Button>
        <Button size="sm" variant="invisible" onClick={() => copyChecked(allRequest)}>
          Copy all as one
        </Button>
        {reviewPage && (
          <ExternalLink href={reviewPage} className="draft-open-github">
            Open on GitHub
          </ExternalLink>
        )}
        <span className="draft-spacer" />
        <Button
          size="sm"
          variant="invisible"
          icon={looks > 0 ? 'alert' : 'check-circle'}
          className={looks > 0 ? 'draft-check-flagged' : 'draft-check-clean'}
          aria-label={
            looks > 0 ? `Pre-post check: ${looks} to look at` : 'Pre-post check: nothing to look at'
          }
          onClick={() =>
            setCheck({
              title: 'Pre-post check',
              scope: 'all',
              copyLabel: '',
              text: () => '',
              after: '',
            })
          }
        >
          {looks > 0 ? `${looks} to check` : 'Check clear'}
        </Button>
      </div>

      <Dialog
        open={check !== undefined}
        onClose={() => setCheck(undefined)}
        title={check?.title ?? 'Pre-post check'}
        width="lg"
        className="draft-dialog"
        footer={
          <>
            {copyError && (
              <span role="alert" className="draft-error-inline">
                {copyError}
              </span>
            )}
            <Button onClick={() => setCheck(undefined)}>Done</Button>
            {check?.copyLabel && (
              <Button
                variant={checkDanger > 0 ? 'danger' : 'primary'}
                icon="copy"
                onClick={() => check && void copyNow(check)}
              >
                {checkDanger > 0 ? `${check.copyLabel} anyway` : check.copyLabel}
              </Button>
            )}
          </>
        }
      >
        <PrePostCheck results={checkResults} onFix={fix} />
      </Dialog>

      <Dialog
        open={regenerating}
        onClose={() => setRegenerating(false)}
        title="Regenerate the draft"
        className="draft-dialog"
        footer={
          <>
            <Button onClick={() => setRegenerating(false)}>Cancel</Button>
            <Button variant="primary" icon="sync" onClick={() => void runRegenerate()}>
              Regenerate
            </Button>
          </>
        }
      >
        <RegeneratePlanView draft={local} />
      </Dialog>
    </div>
  )
}

function RegeneratePlanView({ draft }: { draft: ReviewDraft }) {
  const plan = regeneratePlan(draft)
  return (
    <div className="draft-plan">
      <p>
        The agent’s parts are rebuilt from the current review file. What you edited or wrote stays
        as it is. Comments for findings the review no longer has go, new findings add comments.
      </p>
      <h4 className="draft-subtitle">Rebuilt</h4>
      <ul aria-label="Rebuilt">
        {plan.rebuilt.map((name) => (
          <li key={name}>{revealBidi(name)}</li>
        ))}
      </ul>
      {plan.kept.length > 0 && (
        <>
          <h4 className="draft-subtitle">Kept</h4>
          <ul aria-label="Kept">
            {plan.kept.map((name) => (
              <li key={name}>{revealBidi(name)}</li>
            ))}
          </ul>
        </>
      )}
    </div>
  )
}

function ConflictBanner({
  base,
  local,
  theirs,
  onReapply,
  onDiscard,
}: {
  base: ReviewDraft
  local: ReviewDraft
  theirs: ReviewDraft
  onReapply: () => void
  onDiscard: () => void
}) {
  const mine = localChanges(base, local)
  const count = changeCount(mine)
  return (
    <section className="draft-banner sk-tone-danger" aria-label="Draft conflict">
      <Icon name="alert" size={16} />
      <div className="draft-banner-text">
        <strong>The draft was saved elsewhere since you opened it (now v{theirs.version})</strong>
        <span>
          The current draft: {eventLabel(theirs.event)}, {theirs.comments.length}{' '}
          {theirs.comments.length === 1 ? 'comment' : 'comments'}. You have {count}{' '}
          {count === 1 ? 'change' : 'changes'}
          {mine.body ? ', the summary among them' : ''}. Reapply them on the current draft, or take
          it as it is.
        </span>
        <details className="draft-conflict-theirs">
          <summary>The current draft’s summary</summary>
          <SafeMarkdown>{theirs.body || '_Empty_'}</SafeMarkdown>
        </details>
      </div>
      <span className="draft-banner-actions">
        <Button size="sm" variant="primary" onClick={onReapply}>
          Reapply my changes
        </Button>
        <Button size="sm" onClick={onDiscard}>
          Take the current draft
        </Button>
      </span>
    </section>
  )
}
