// The draft's pure parts: origins on edit, the 409 reapply, the regenerate plan, GitHub anchors and copy text
import { describe, expect, it } from 'vitest'
import { allAsOneComment, lineAnchor, lineUrl, sha256Hex } from './github'
import {
  byFileAndLine,
  describeRegeneration,
  intoSummary,
  localChanges,
  reapply,
  regeneratePlan,
  removeComment,
  setBody,
  setCommentBody,
  updateComment,
  type DraftComment,
  type ReviewDraft,
} from './model'

const comment = (id: string, over: Partial<DraftComment> = {}): DraftComment => ({
  id,
  path: 'polymon/handlers/ExperimentHandler.java',
  side: 'HEAD',
  lines: { start: 10, end: 10 },
  body: `text of ${id}`,
  origin: 'AGENT',
  posted: false,
  ...over,
})

const draft = (over: Partial<ReviewDraft> = {}): ReviewDraft => ({
  pr: 18287,
  head: 'a'.repeat(40),
  version: 3,
  event: 'COMMENT',
  body: 'summary',
  bodyOrigin: 'AGENT',
  comments: [comment('c1'), comment('c2', { lines: { start: 20, end: 22 } })],
  ...over,
})

describe('editing', () => {
  it('generated text the user changes is edited by them, at once', () => {
    const saved = draft()
    const edited = setCommentBody(setBody(saved, 'mine', saved), 'c1', 'changed', saved)
    expect(edited.bodyOrigin).toBe('EDITED')
    expect(edited.comments[0].origin).toBe('EDITED')
    expect(setBody(edited, 'summary', saved).bodyOrigin).toBe('AGENT')
  })

  it('comments go by file, then line, base before head', () => {
    const groups = byFileAndLine([
      comment('b', { path: 'z.java', lines: { start: 5, end: 5 } }),
      comment('a2', { lines: { start: 9, end: 9 } }),
      comment('a1', { lines: { start: 9, end: 9 }, side: 'BASE' }),
      comment('a0', { lines: { start: 1, end: 3 } }),
    ])
    expect(groups.map(([path, list]) => [path, list.map((c) => c.id)])).toEqual([
      ['polymon/handlers/ExperimentHandler.java', ['a0', 'a1', 'a2']],
      ['z.java', ['b']],
    ])
  })

  it('a lost comment moves into the summary under its path:line heading', () => {
    const saved = draft()
    const next = intoSummary(saved, 'c2', saved)
    expect(next.comments.map((c) => c.id)).toEqual(['c1'])
    expect(next.body).toBe(
      'summary\n\n**`polymon/handlers/ExperimentHandler.java:20-22`**\n\ntext of c2',
    )
    expect(next.bodyOrigin).toBe('EDITED')
  })
})

describe('a 409: reapplying the user’s changes on the current draft', () => {
  it('keeps their changes and takes everything else from the current draft', () => {
    const saved = draft()
    const mine = updateComment(
      setCommentBody(removeComment(setBody(saved, 'my summary', saved), 'c2'), 'c1', 'mine', saved),
      'c1',
      { posted: true },
    )
    const theirs = draft({
      version: 5,
      event: 'APPROVE',
      comments: [
        comment('c1', { body: 'their c1', origin: 'EDITED' }),
        comment('c2', { body: 'their c2' }),
        comment('c3', { body: 'their new one', origin: 'HUMAN' }),
      ],
    })
    expect(localChanges(saved, mine)).toEqual({
      event: false,
      body: true,
      comments: ['c1'],
      removed: ['c2'],
    })
    const merged = reapply(saved, mine, theirs)
    expect(merged.version).toBe(5)
    expect(merged.event).toBe('APPROVE')
    expect(merged.body).toBe('my summary')
    expect(merged.bodyOrigin).toBe('EDITED')
    expect(merged.comments).toEqual([
      comment('c1', { body: 'mine', origin: 'EDITED', posted: true }),
      comment('c3', { body: 'their new one', origin: 'HUMAN' }),
    ])
  })

  it('a comment the user added, and one they changed that was deleted since, come back', () => {
    const saved = draft()
    const added = comment('u-1', { origin: 'HUMAN', body: 'new' })
    const mine = { ...setCommentBody(saved, 'c2', 'kept', saved), comments: [] as DraftComment[] }
    mine.comments = [saved.comments[0], { ...saved.comments[1], body: 'kept' }, added]
    const theirs = draft({ version: 4, comments: [comment('c1')] })
    expect(reapply(saved, mine, theirs).comments.map((c) => [c.id, c.body])).toEqual([
      ['c1', 'text of c1'],
      ['c2', 'kept'],
      ['u-1', 'new'],
    ])
  })
})

describe('regenerate', () => {
  it('lists what is rebuilt and what is kept, before it runs', () => {
    const plan = regeneratePlan(
      draft({
        bodyOrigin: 'EDITED',
        comments: [
          comment('c1'),
          comment('c2', { origin: 'EDITED' }),
          comment('u', { origin: 'HUMAN', lines: { start: 30, end: 30 } }),
        ],
      }),
    )
    expect(plan.rebuilt).toEqual([
      'The event, when it is the agent’s',
      'polymon/handlers/ExperimentHandler.java:10',
    ])
    expect(plan.kept).toEqual([
      'The summary',
      'polymon/handlers/ExperimentHandler.java:10 (edited by you)',
      'polymon/handlers/ExperimentHandler.java:30 (yours)',
    ])
  })

  it('names what changed and what the user’s edits kept', () => {
    const before = draft()
    expect(
      describeRegeneration({ draft: before, changed: ['body', 'c1', 'c2'], kept: ['c2'] }, before),
    ).toEqual({
      changed: ['the summary', 'polymon/handlers/ExperimentHandler.java:10'],
      kept: ['polymon/handlers/ExperimentHandler.java:20-22'],
    })
  })
})

describe('GitHub', () => {
  it('SHA-256 through crypto.subtle matches a fixed value', async () => {
    expect(await sha256Hex('polymon/handlers/ExperimentHandler.java')).toBe(
      '3cccfc6445e40994b38157333e00b42008b8ccff7307f29f5fadb484b17f14ca',
    )
  })

  it('line anchors: R on the head side, L on the base side, a range for several lines', async () => {
    const path = 'polymon/handlers/ExperimentHandler.java'
    const hash = '3cccfc6445e40994b38157333e00b42008b8ccff7307f29f5fadb484b17f14ca'
    expect(await lineAnchor({ path, side: 'HEAD', lines: { start: 12, end: 12 } })).toBe(
      `diff-${hash}R12`,
    )
    expect(await lineAnchor({ path, side: 'BASE', lines: { start: 3, end: 5 } })).toBe(
      `diff-${hash}L3-L5`,
    )
    expect(
      await lineUrl('https://github.com/org/repo', 7, {
        path,
        side: 'HEAD',
        lines: { start: 1, end: 1 },
      }),
    ).toBe(`https://github.com/org/repo/pull/7/files#diff-${hash}R1`)
    expect(await lineUrl(undefined, 7, { path, side: 'HEAD', lines: { start: 1, end: 1 } })).toBe(
      undefined,
    )
    expect(
      await lineUrl('javascript:alert(1)', 7, { path, side: 'HEAD', lines: { start: 1, end: 1 } }),
    ).toBe(undefined)
  })

  it('copies the whole review as one comment with path:line headings', () => {
    expect(allAsOneComment(draft())).toBe(
      [
        'summary',
        '**`polymon/handlers/ExperimentHandler.java:10`**\n\ntext of c1',
        '**`polymon/handlers/ExperimentHandler.java:20-22`**\n\ntext of c2',
      ].join('\n\n---\n\n'),
    )
  })
})
