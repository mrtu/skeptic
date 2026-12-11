import { describe, expect, it } from 'vitest'
import { seedFindings } from '../../mocks/edits'
import type { Finding, PendingEdit } from './api'
import {
  canAccept,
  canVoid,
  describePendingEdit,
  findingsWithPending,
  pendingCount,
} from './pending'

function edit(kind: PendingEdit['kind'], payload?: Record<string, unknown>): PendingEdit {
  return {
    id: `${kind}-1`,
    kind,
    payload: payload as PendingEdit['payload'],
    createdAt: '2026-12-07T10:00:00Z',
  }
}

function finding(patch: Partial<Finding> = {}): Finding {
  return { ...seedFindings()[0], ...patch }
}

describe('pending edits', () => {
  it('counts edits and the findings that have them', () => {
    const findings = [
      finding({ pendingEdits: [edit('severity'), edit('text')] }),
      finding({ pendingEdits: [] }),
      finding({ pendingEdits: [edit('void')] }),
    ]
    expect(pendingCount(findings)).toBe(3)
    expect(findingsWithPending(findings)).toHaveLength(2)
    expect(pendingCount([])).toBe(0)
  })

  it('describes each kind in plain words', () => {
    expect(describePendingEdit(edit('add'))).toBe('Added by you')
    expect(describePendingEdit(edit('accept'))).toBe('Accepted')
    expect(describePendingEdit(edit('void', { reason: 'dup' }))).toBe('Voided - dup')
    expect(describePendingEdit(edit('void'))).toBe('Voided')
    expect(describePendingEdit(edit('void', { reason: 42 }))).toBe('Voided')
    expect(describePendingEdit(edit('severity', { severity: 'NIT' }))).toBe('Severity to NIT')
    expect(describePendingEdit(edit('severity'))).toBe('Severity changed')
    expect(describePendingEdit(edit('text'))).toBe('Title or text edited')
  })

  it('offers accept for a draft only, once', () => {
    expect(canAccept(finding({ status: 'DRAFT' }))).toBe(true)
    expect(canAccept(finding({ status: 'OPEN' }))).toBe(false)
    expect(canAccept(finding({ status: 'DRAFT', pendingEdits: [edit('accept')] }))).toBe(false)
  })

  it('offers void until the finding is voided or a void is pending', () => {
    expect(canVoid(finding({ status: 'OPEN' }))).toBe(true)
    expect(canVoid(finding({ status: 'DRAFT', pendingEdits: [edit('severity')] }))).toBe(true)
    expect(canVoid(finding({ status: 'VOIDED' }))).toBe(false)
    expect(canVoid(finding({ status: 'OPEN', pendingEdits: [edit('void')] }))).toBe(false)
  })

  it('shows every invisible character of the untrusted reason and where as a marker (T6-8)', () => {
    expect(describePendingEdit(edit('void', { reason: 'cba\u202Eabc' }))).toBe(
      'Voided - cba⟨U+202E⟩abc',
    )
    expect(describePendingEdit(edit('reopen', { reason: 'x\u200By' }))).toBe(
      'Reopened - x⟨U+200B⟩y',
    )
    expect(describePendingEdit(edit('anchor', { where: '`a.ts:1`\u2066' }))).toBe(
      'Moved - `a.ts:1`⟨U+2066⟩',
    )
  })
})
