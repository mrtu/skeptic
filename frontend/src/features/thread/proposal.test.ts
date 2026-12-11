import { describe, expect, it } from 'vitest'
import type { Finding, PendingEdit } from './api'
import { codePoints, messageProblems } from './limits'
import { checkProposal, decisionOf, evidenceOf, fieldChanges, summary } from './proposal'
import { textDiff } from './textDiff'

const finding = {
  key: 'k',
  title: 'Name the constant',
  body: '- **What:** The delay is a magic number.\n- **Rule:** Readability',
  severity: 'SUGGESTION',
  pendingEdits: [{ id: 'p1', kind: 'severity', payload: {}, createdAt: '' }],
  closedEdits: [
    {
      id: 'c1',
      finding: 'k',
      kind: 'void',
      payload: {},
      createdAt: '',
      state: 'REJECTED',
      lapsed: false,
      closedBy: 'you',
      closedAt: '',
    },
  ],
} as unknown as Finding

const edit = (kind: PendingEdit['kind'], payload: Record<string, unknown>) =>
  ({ id: 'e', kind, payload, createdAt: '' }) as PendingEdit

describe('a proposal', () => {
  it('is summed up in one line by kind', () => {
    expect(summary(edit('severity', { from: 'WARNING', severity: 'NIT' }))).toBe(
      'severity Warning → Nit',
    )
    expect(summary(edit('text', { what: 'x', anchors: [] }))).toBe('text: What')
    expect(
      summary(
        edit('text', {
          anchors: [{ commit: 'c', path: 'A.java', side: 'HEAD', lines: { start: 1, end: 2 } }],
        }),
      ),
    ).toBe('text: 1 evidence anchor')
    expect(summary(edit('void', { reason: 'r' }))).toBe('void the finding')
  })

  it('compares each field it changes with the finding as it is', () => {
    expect(fieldChanges(edit('text', { what: 'A named constant.' }), finding)).toEqual([
      {
        name: 'what',
        label: 'What',
        before: 'The delay is a magic number.',
        after: 'A named constant.',
      },
    ])
  })

  it('leaves malformed evidence out', () => {
    expect(evidenceOf(edit('text', { anchors: [{ path: 1 }, 'x', null] }))).toEqual([])
  })

  it('checks only the text it would write, per field', () => {
    const checked = checkProposal(edit('text', { what: 'Ask @org/team', title: 'Plain' }))
    expect(checked.map((c) => [c.name, c.items.map((i) => i.rule)])).toEqual([
      ['What', ['mention']],
    ])
  })

  it('says where it stands: waiting, accepted or closed', () => {
    expect(decisionOf('p1', [], finding).state).toBe('accepted')
    expect(decisionOf('c1', [], finding).state).toBe('closed')
    expect(decisionOf('x', [edit('text', {})], finding).state).toBe('unknown')
  })
})

describe('the word diff', () => {
  it('keeps what is common and marks what went and came', () => {
    expect(textDiff('the delay is magic', 'the named delay is constant')).toEqual([
      { op: 'same', text: 'the ' },
      { op: 'ins', text: 'named ' },
      { op: 'same', text: 'delay is ' },
      { op: 'del', text: 'magic' },
      { op: 'ins', text: 'constant' },
    ])
  })

  it('falls back to all before against all after for very long fields', () => {
    const long = 'a '.repeat(600)
    expect(textDiff(long, `${long}b`).map((p) => p.op)).toEqual(['del', 'ins'])
  })
})

describe('message limits', () => {
  it('count code points, not UTF-16 units', () => {
    expect(codePoints('👩‍💻')).toBe(3)
    expect(messageProblems('😀'.repeat(4000), undefined)).toEqual([])
    expect(messageProblems('😀'.repeat(4001), undefined)).toEqual([
      'The message is 1 character over 4000.',
    ])
    expect(messageProblems('ok', 'x'.repeat(16001))).toEqual([
      'The context is 1 character over 16000.',
    ])
    expect(messageProblems('  ', undefined)).toEqual(['Write a message first.'])
  })
})
