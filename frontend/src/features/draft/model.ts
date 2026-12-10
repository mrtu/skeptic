import type { components } from '../../api/schema'

type Schemas = components['schemas']
export type ReviewDraft = Schemas['ReviewDraft']
export type DraftComment = Schemas['DraftComment']
export type DraftOrigin = Schemas['DraftOrigin']
export type DraftEvent = ReviewDraft['event']
export type DraftRegeneration = Schemas['DraftRegeneration']
export type Side = Schemas['Side']
export type LineRange = Schemas['LineRange']

/** The contract's limits (`ReviewDraft`, `DraftComment`): GitHub's own. */
export const DRAFT_LIMITS = { body: 65_536, comments: 200, commentId: 64 } as const

export const EVENTS: readonly { id: DraftEvent; label: string; hint: string }[] = [
  { id: 'COMMENT', label: 'Comment', hint: 'Feedback without approval' },
  { id: 'APPROVE', label: 'Approve', hint: 'Approve the PR' },
  { id: 'REQUEST_CHANGES', label: 'Request changes', hint: 'Feedback that must be addressed' },
]

export function eventLabel(event: DraftEvent): string {
  return EVENTS.find((e) => e.id === event)?.label ?? event
}

/** `path:12` or `path:12-14`, the way the comments and "Copy all" name a line comment. */
export function lineLabel(lines: LineRange): string {
  return lines.end > lines.start ? `${lines.start}-${lines.end}` : `${lines.start}`
}

/**
 * Text as one code span, however many backticks it holds: the fence is one longer than its longest run, padded with
 * a space where the text starts or ends with a backtick, so a path cannot close the span and post a mention or HTML.
 */
export function codeSpan(raw: string): string {
  // A line break could end the paragraph, and with it the span
  const text = raw.replace(/[\r\n]/g, ' ')
  const longest = Math.max(0, ...[...text.matchAll(/`+/g)].map((m) => m[0].length))
  const fence = '`'.repeat(longest + 1)
  const pad = text.startsWith('`') || text.endsWith('`') ? ' ' : ''
  return `${fence}${pad}${text}${pad}${fence}`
}

/** Comments by file, then by line, in the order GitHub shows them. */
export function byFileAndLine(comments: readonly DraftComment[]): [string, DraftComment[]][] {
  const groups = new Map<string, DraftComment[]>()
  for (const comment of comments) {
    const list = groups.get(comment.path) ?? []
    list.push(comment)
    groups.set(comment.path, list)
  }
  return [...groups.entries()]
    .sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0))
    .map(([path, list]) => [
      path,
      [...list].sort(
        (a, b) =>
          a.lines.start - b.lines.start ||
          a.lines.end - b.lines.end ||
          (a.side === b.side ? 0 : a.side === 'BASE' ? -1 : 1),
      ),
    ])
}

/** A comment ID of the client's choosing, as the contract allows (`^[A-Za-z0-9_-]{1,64}$`). */
export function newCommentId(random: () => string = randomHex): string {
  return `u-${random()}`
}

function randomHex(): string {
  const bytes = new Uint8Array(8)
  crypto.getRandomValues(bytes)
  return [...bytes].map((b) => b.toString(16).padStart(2, '0')).join('')
}

/**
 * The origin the server will give a part once saved, shown at once: generated text the user changed is EDITED, and
 * EDITED text changed back to the generated text stays EDITED until the server says otherwise.
 */
function editedOrigin(origin: DraftOrigin, changed: boolean): DraftOrigin {
  return origin === 'AGENT' && changed ? 'EDITED' : origin
}

export function setBody(draft: ReviewDraft, body: string, saved: ReviewDraft): ReviewDraft {
  return { ...draft, body, bodyOrigin: editedOrigin(saved.bodyOrigin, body !== saved.body) }
}

export function setCommentBody(
  draft: ReviewDraft,
  id: string,
  body: string,
  saved: ReviewDraft,
): ReviewDraft {
  const was = saved.comments.find((c) => c.id === id)
  return {
    ...draft,
    comments: draft.comments.map((c) =>
      c.id === id
        ? {
            ...c,
            body,
            origin: was ? editedOrigin(was.origin, body !== was.body) : c.origin,
          }
        : c,
    ),
  }
}

export function updateComment(
  draft: ReviewDraft,
  id: string,
  change: Partial<Pick<DraftComment, 'posted' | 'lines' | 'side' | 'path'>>,
): ReviewDraft {
  return {
    ...draft,
    comments: draft.comments.map((c) => (c.id === id ? { ...c, ...change } : c)),
  }
}

export function removeComment(draft: ReviewDraft, id: string): ReviewDraft {
  return { ...draft, comments: draft.comments.filter((c) => c.id !== id) }
}

export function addComment(draft: ReviewDraft, comment: DraftComment): ReviewDraft {
  return { ...draft, comments: [...draft.comments, comment] }
}

/** The parts a PUT carries: what the server reads back. Ignored fields stay out of the comparison. */
function comparable(draft: ReviewDraft) {
  return {
    event: draft.event,
    body: draft.body,
    head: draft.head,
    comments: draft.comments.map((c) => ({
      id: c.id,
      path: c.path,
      side: c.side,
      lines: c.lines,
      body: c.body,
      posted: c.posted,
      finding: c.finding,
    })),
  }
}

export function sameDraft(a: ReviewDraft, b: ReviewDraft): boolean {
  return JSON.stringify(comparable(a)) === JSON.stringify(comparable(b))
}

/** What the user changed since the saved draft, for the 409 notice and the reapply. */
export interface LocalChanges {
  event: boolean
  body: boolean
  /** Comments added or changed (text, lines or posted tick). */
  comments: string[]
  removed: string[]
}

export function localChanges(saved: ReviewDraft, mine: ReviewDraft): LocalChanges {
  const before = new Map(saved.comments.map((c) => [c.id, c]))
  const after = new Set(mine.comments.map((c) => c.id))
  const comments = mine.comments
    .filter((c) => {
      const was = before.get(c.id)
      return (
        !was ||
        was.body !== c.body ||
        was.posted !== c.posted ||
        was.side !== c.side ||
        was.lines.start !== c.lines.start ||
        was.lines.end !== c.lines.end
      )
    })
    .map((c) => c.id)
  return {
    event: saved.event !== mine.event,
    body: saved.body !== mine.body,
    comments,
    removed: saved.comments.filter((c) => !after.has(c.id)).map((c) => c.id),
  }
}

export function changeCount(changes: LocalChanges): number {
  return (
    (changes.event ? 1 : 0) +
    (changes.body ? 1 : 0) +
    changes.comments.length +
    changes.removed.length
  )
}

/**
 * The 409 answer (DRAFT_CONFLICT): the user's changes since `saved`, applied onto the current draft `theirs`. A part
 * only the user changed takes the user's value, a part they did not touch keeps the current one. A comment the user
 * changed that was deleted since comes back, a comment the user deleted goes. The result carries `theirs`'s version,
 * so the next save is checked against it.
 */
export function reapply(saved: ReviewDraft, mine: ReviewDraft, theirs: ReviewDraft): ReviewDraft {
  const changes = localChanges(saved, mine)
  const touched = new Set(changes.comments)
  const removed = new Set(changes.removed)
  const mineById = new Map(mine.comments.map((c) => [c.id, c]))
  const comments: DraftComment[] = []
  const seen = new Set<string>()
  for (const theirComment of theirs.comments) {
    seen.add(theirComment.id)
    if (removed.has(theirComment.id)) continue
    const own = touched.has(theirComment.id) ? mineById.get(theirComment.id) : undefined
    if (!own) {
      comments.push(theirComment)
      continue
    }
    const was = saved.comments.find((c) => c.id === own.id)
    comments.push({
      ...theirComment,
      ...(was && was.body === own.body
        ? {}
        : { body: own.body, origin: own.origin === 'HUMAN' ? 'HUMAN' : 'EDITED' }),
      ...(was && was.posted === own.posted ? {} : { posted: own.posted }),
      ...(was && was.side === own.side && sameLines(was.lines, own.lines)
        ? {}
        : { side: own.side, lines: own.lines }),
    })
  }
  for (const id of changes.comments) {
    if (!seen.has(id)) {
      const own = mineById.get(id)
      if (own) comments.push(own)
    }
  }
  return {
    ...theirs,
    ...(changes.event ? { event: mine.event } : {}),
    ...(changes.body
      ? { body: mine.body, bodyOrigin: mine.bodyOrigin === 'HUMAN' ? 'HUMAN' : 'EDITED' }
      : {}),
    comments,
  }
}

function sameLines(a: LineRange, b: LineRange): boolean {
  return a.start === b.start && a.end === b.end
}

/**
 * What Regenerate will do, listed before it runs (UX §5): every agent part is rebuilt from the review file, every
 * part the user edited or wrote is kept.
 */
export interface RegeneratePlan {
  rebuilt: string[]
  kept: string[]
}

export function regeneratePlan(draft: ReviewDraft): RegeneratePlan {
  const rebuilt: string[] = []
  const kept: string[] = []
  ;(draft.bodyOrigin === 'AGENT' ? rebuilt : kept).push('The summary')
  rebuilt.push('The event, when it is the agent’s')
  for (const [path, comments] of byFileAndLine(draft.comments)) {
    for (const c of comments) {
      const name = `${path}:${lineLabel(c.lines)}`
      if (c.origin === 'AGENT') rebuilt.push(name)
      else kept.push(`${name} (${c.origin === 'HUMAN' ? 'yours' : 'edited by you'})`)
    }
  }
  return { rebuilt, kept }
}

/** Describes a regeneration's answer: `changed` names parts, `kept` the changes the user's edits kept out. */
export function describeRegeneration(
  result: DraftRegeneration,
  before: ReviewDraft,
): { changed: string[]; kept: string[] } {
  const name = (id: string): string => {
    if (id === 'body') return 'the summary'
    if (id === 'event') return 'the event'
    const comment =
      result.draft.comments.find((c) => c.id === id) ?? before.comments.find((c) => c.id === id)
    return comment ? `${comment.path}:${lineLabel(comment.lines)}` : 'a comment'
  }
  const kept = new Set(result.kept ?? [])
  return {
    changed: result.changed.filter((id) => !kept.has(id)).map(name),
    kept: [...kept].map(name),
  }
}

/** Comments whose lines are gone at the latest head: a move refuses them until each is placed again or deleted. */
export function lostComments(draft: ReviewDraft): DraftComment[] {
  return draft.outdated ? draft.comments.filter((c) => c.anchorState === 'LOST') : []
}

/**
 * The draft moved to the latest head (the PUT the server takes as a move): every comment is sent back at its lines at
 * the draft's head and the server carries it to its `latestLines`.
 */
export function movedTo(draft: ReviewDraft, head: string): ReviewDraft {
  return { ...draft, head }
}

/** A lost comment's text, moved into the summary under its `path:line` heading, so it is not lost with its lines. */
export function intoSummary(draft: ReviewDraft, id: string, saved: ReviewDraft): ReviewDraft {
  const comment = draft.comments.find((c) => c.id === id)
  if (!comment) return draft
  const section = `**${codeSpan(`${comment.path}:${lineLabel(comment.lines)}`)}**\n\n${comment.body.trim()}`
  const body = draft.body.trim() === '' ? section : `${draft.body.trimEnd()}\n\n${section}`
  return removeComment(setBody(draft, body, saved), id)
}
