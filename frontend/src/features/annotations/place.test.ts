import { describe, expect, it } from 'vitest'
import {
  ANNOTATION_MOCK_ITEMS,
  annotationPage,
  ANNOTATION_ANALYSING_PR,
} from '../../mocks/annotations'
import { DEFAULT_FILTER, parseFilter } from './filter'
import {
  annotationsByPath,
  annotationsOfFile,
  badgesByPath,
  findingsNotOnPage,
  kindState,
  unavailableSources,
  zoneId,
} from './place'
import { annotation, linesTarget, symbolTarget, TEST_HEAD } from './testing'
import type { Finding } from './types'

describe('zoneId', () => {
  it('keeps the ids reveals have always asked for', () => {
    const t = [linesTarget('a', 'HEAD', 1), linesTarget('a', 'HEAD', 2)]
    expect(zoneId(annotation({ kind: 'finding', id: 'K', targets: t }), 1)).toBe('finding:K:1')
    expect(zoneId(annotation({ kind: 'hint', id: 'h', targets: t }), 0)).toBe('hint:h')
    expect(zoneId(annotation({ kind: 'github-thread', id: 't', targets: t }), 0)).toBe('thread:t')
    expect(zoneId(annotation({ kind: 'graph-note', id: 'g', targets: t }), 0)).toBe(
      'graph-note:g:0',
    )
  })
})

describe('annotationsByPath', () => {
  it('places a symbol at its declaration, skips one the index cannot place, and keeps file-wide ones', () => {
    const items = [
      annotation({
        kind: 'graph-note',
        id: 'g',
        targets: [symbolTarget('a.B#c()', { path: 'B.java', start: 4, end: 9 })],
      }),
      annotation({ kind: 'graph-note', id: 'u', targets: [symbolTarget('a.B#gone()')] }),
      annotation({
        kind: 'signal',
        id: 's',
        targets: [
          {
            ...linesTarget('B.java', 'HEAD', 1),
            resolved: {
              state: 'CURRENT',
              inDiff: true,
              at: { ...linesTarget('B.java', 'HEAD', 1).ref, lines: undefined },
            },
          },
        ],
      }),
    ]
    const file = annotationsByPath(items, DEFAULT_FILTER).get('B.java')!
    expect(file.lines.map((t) => [t.item.id, t.start, t.end, t.item.surface])).toEqual([
      ['graph-note:g:0', 4, 9, 'zone'],
    ])
    expect(file.file.map((i) => i.id)).toEqual(['signal:s:0'])
  })

  it('drops kinds and sources the filter turns off, and keeps a lost gutter mark nowhere', () => {
    const lost = { state: 'LOST' as const, at: undefined, inDiff: false, reason: 'Gone' }
    const items = [
      annotation({ kind: 'proposal-evidence', id: 'p', targets: [linesTarget('a', 'BASE', 1)] }),
      annotation({ kind: 'github-thread', id: 't', targets: [linesTarget('a', 'HEAD', 1)] }),
      annotation({
        kind: 'signal',
        id: 's',
        targets: [linesTarget('a', 'HEAD', 2, 2, { resolved: lost })],
      }),
      annotation({
        kind: 'finding',
        id: 'f',
        targets: [linesTarget('a', 'HEAD', 3, 3, { resolved: lost })],
      }),
    ]
    const file = annotationsByPath(items, parseFilter('-GITHUB')).get('a')!
    expect(file.lines).toEqual([])
    expect(file.lost.map((i) => i.id)).toEqual(['finding:f:0'])
    // Proposal evidence is off by default, and shows once the filter turns it on
    const on = annotationsByPath(items, parseFilter('proposal-evidence:gutter')).get('a')!
    expect(on.lines.map((t) => t.item.id)).toEqual(['proposal-evidence:p:0', 'thread:t'])
  })

  it('gives a renamed file its old path’s base-side targets', () => {
    const items = [
      annotation({ kind: 'finding', id: 'old', targets: [linesTarget('Old.java', 'BASE', 5)] }),
      annotation({ kind: 'finding', id: 'stale', targets: [linesTarget('Old.java', 'HEAD', 5)] }),
      annotation({ kind: 'finding', id: 'new', targets: [linesTarget('New.java', 'HEAD', 5)] }),
    ]
    const byPath = annotationsByPath(items, DEFAULT_FILTER)
    const card = annotationsOfFile(byPath, 'New.java', 'Old.java')
    expect(card.lines.map((t) => t.item.id)).toEqual(['finding:new:0', 'finding:old:0'])
  })

  it('places every kind of the mock page that the diff shows in a file of the PR', () => {
    const byPath = annotationsByPath(ANNOTATION_MOCK_ITEMS, parseFilter('proposal-evidence:gutter'))
    const kinds = new Set(
      [...byPath.values()]
        .flatMap((f) => [...f.lines, ...f.lost.map((item) => ({ item }))])
        .map((t) => t.item.annotation.kind),
    )
    for (const kind of ['finding', 'hint', 'github-thread', 'graph-note', 'flow-step', 'signal']) {
      expect(kinds).toContain(kind)
    }
    expect(kinds).not.toContain('story-node')
  })
})

describe('badgesByPath', () => {
  it('counts an annotation once per file, with the worst severity and the strongest tone', () => {
    const items = [
      annotation({
        kind: 'finding',
        id: '1',
        severity: 'NIT',
        tone: 'neutral',
        targets: [linesTarget('a', 'HEAD', 1), linesTarget('a', 'HEAD', 5)],
      }),
      annotation({
        kind: 'finding',
        id: '2',
        severity: 'BLOCKER',
        tone: 'danger',
        targets: [linesTarget('a', 'HEAD', 2), linesTarget('b', 'HEAD', 2)],
      }),
      annotation({ kind: 'hint', id: 'h', tone: 'accent', targets: [linesTarget('a', 'HEAD', 3)] }),
      annotation({ kind: 'signal', id: 's', targets: [linesTarget('a', 'HEAD', 3)] }),
    ]
    const badges = badgesByPath(items, DEFAULT_FILTER)
    expect(badges.get('a')).toEqual([
      { kind: 'finding', count: 2, worst: 'BLOCKER', tone: 'danger' },
      { kind: 'hint', count: 1, tone: 'accent' },
    ])
    expect(badges.get('b')).toEqual([
      { kind: 'finding', count: 1, worst: 'BLOCKER', tone: 'danger' },
    ])
    // The same filter as the diff: hints off, no hint badge
    expect(
      badgesByPath(items, parseFilter('hint:off'))
        .get('a')!
        .map((b) => b.kind),
    ).toEqual(['finding'])
  })

  it('does not lower the worst severity', () => {
    const items = [
      annotation({
        kind: 'finding',
        id: '1',
        severity: 'WARNING',
        targets: [linesTarget('a', 'HEAD', 1)],
      }),
      annotation({
        kind: 'finding',
        id: '2',
        severity: 'NIT',
        targets: [linesTarget('a', 'HEAD', 2)],
      }),
    ]
    expect(badgesByPath(items, DEFAULT_FILTER).get('a')![0]!.worst).toBe('WARNING')
  })
})

describe('the batch status', () => {
  it('names the provider of a kind that did not answer, never as none', () => {
    const page = annotationPage(ANNOTATION_ANALYSING_PR, new URL('http://x/'))
    expect(kindState(page, 'signal')?.state).toBe('NOT_RUN')
    expect(kindState(page, 'overlay-note')?.state).toBe('OFF')
    expect(kindState(page, 'github-thread')).toBeUndefined()
    expect(unavailableSources(page).map((s) => s.source)).not.toContain('threads')
  })
})

describe('findingsNotOnPage', () => {
  const finding = (key: string, commit = TEST_HEAD): Finding => ({
    key,
    pr: 1,
    severity: 'BLOCKER',
    title: 'Just added',
    introduced: 'INTRODUCED',
    origin: 'HUMAN',
    status: 'OPEN',
    anchors: [
      {
        commit,
        path: 'a.java',
        side: 'HEAD',
        lines: { start: 3, end: 4 },
        role: 'PRIMARY',
        derived: false,
      },
    ],
    flow: [],
    pendingEdits: [],
  })
  const page = annotationPage(18340, new URL('http://x/'))
  const onPage = page.items.find((a) => a.kind === 'finding')!.owner.id

  it('draws a finding the page does not carry yet from its anchors, and leaves the page’s own alone', () => {
    const extra = findingsNotOnPage(page, [finding('NEW'), finding(onPage)], TEST_HEAD)
    expect(extra.map((a) => a.id)).toEqual(['finding:NEW'])
    const placed = annotationsByPath(extra, DEFAULT_FILTER).get('a.java')!
    expect(placed.lines.map((t) => [t.item.id, t.start, t.end])).toEqual([['finding:NEW:0', 3, 4]])
    expect(extra[0]!.source).toBe('USER')
    expect(extra[0]!.status.tone).toBe('danger')
    // Made at another commit: carried as it was, never claimed to be at the head
    expect(
      findingsNotOnPage(page, [finding('OLD', 'c'.repeat(40))], TEST_HEAD)[0]!.targets[0]!.resolved
        .state,
    ).toBe('UNCHANGED')
  })

  it('fills nothing in for a findings provider that did not answer', () => {
    const failed = {
      ...page,
      sources: [{ source: 'findings', kinds: ['finding' as const], state: 'FAILED' as const }],
    }
    expect(findingsNotOnPage(failed, [finding('NEW')], TEST_HEAD)).toEqual([])
    expect(findingsNotOnPage(undefined, [finding('NEW')], TEST_HEAD)).toEqual([])
  })
})
