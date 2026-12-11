import { useMutation, useQueryClient } from '@tanstack/react-query'
import { activityKey, eventsKey } from '../history/keys'
import {
  addFinding,
  undoEdit,
  type EditError,
  type Finding,
  type NewFinding,
  type PendingEdit,
} from './api'
import { FIELD_NAMES, fieldsOf, whereOf, type SkillFields } from './fields'
import { LINE_MAX, TITLE_MAX } from './limits'
import { pendingOf } from './pending'

/** The finding's pending reopen, when it has one. */
export function reopenOf(finding: Finding) {
  return pendingOf(finding).find((e) => e.kind === 'reopen')
}

/** The findings a REOPEN_NEEDS_NEW_ID refusal is about: those with a pending reopen, named in `errors` if any are. */
export function refusedReopens(findings: readonly Finding[], errors: readonly string[]): Finding[] {
  const reopening = findings.filter((f) => reopenOf(f) !== undefined)
  const named = reopening.filter((f) => errors.some((e) => e.includes(f.fileId ?? f.key)))
  return named.length > 0 ? named : reopening
}

function line(text: string, max: number): string {
  const one = text.replace(/[\r\n]+/g, ' ').trim()
  return [...one].length > max ? [...one].slice(0, max - 1).join('') + '…' : one
}

function textOf(payload: PendingEdit['payload'] | undefined): Partial<SkillFields> {
  const record = (payload ?? {}) as Record<string, unknown>
  const out: Partial<SkillFields> = {}
  for (const name of FIELD_NAMES) {
    const value = record[name]
    if (typeof value === 'string' && value !== '') out[name] = value
  }
  return out
}

/**
 * The finding as a new one (THR §3.3): its stored text, its primary anchor, and "Reopens <id>" in What, which the
 * contract's REOPEN_NEEDS_NEW_ID asks for. The text comes from the reopen's payload, which carries the stored text
 * the app keeps for a closed finding: a closed finding has no body to read it from (wave THR review, T6-2). Without
 * one, the finding's body, and a field neither has names the finding it reopens.
 */
export function readdedAs(finding: Finding, reopen?: Pick<PendingEdit, 'payload'>): NewFinding {
  const fields = { ...fieldsOf(finding.title, finding.body), ...textOf(reopen?.payload) }
  const id = finding.fileId ?? finding.key
  const primary = finding.anchors.find((a) => a.role === 'PRIMARY') ?? finding.anchors[0]
  const fallback = `As in ${id}`
  const where =
    fields.where ||
    (primary ? whereOf(primary.path, primary.lines.start, primary.lines.end) : fallback)
  const failure = fields.failure || (finding.severity === 'NIT' ? '' : fallback)
  return {
    severity: finding.severity,
    title: line(fields.title || finding.title, TITLE_MAX),
    where: line(where, LINE_MAX),
    what: line(`Reopens ${id}. ${fields.what || fallback}`, LINE_MAX),
    ...(failure ? { failure: line(failure, LINE_MAX) } : {}),
    rule: line(fields.rule || fallback, LINE_MAX),
    introduced: finding.introduced ?? 'INTRODUCED',
    anchor: primary
      ? { head: primary.commit, path: primary.path, side: primary.side, lines: primary.lines }
      : { path: '', side: 'HEAD', lines: { start: 1, end: 1 } },
  }
}

/**
 * "Re-add as a new finding" after REOPEN_NEEDS_NEW_ID: the finding is added again with a new id, then its reopen is
 * undone, in that order so a failure never loses the reopen. The findings are read again after.
 */
export function useReaddAsNew(pr: number) {
  const client = useQueryClient()
  return useMutation<Finding, EditError | Error, Finding>({
    mutationFn: async (finding) => {
      const reopen = reopenOf(finding)
      const added = await addFinding(pr, readdedAs(finding, reopen))
      if (reopen) await undoEdit(reopen.id)
      return added
    },
    onSettled: (_added, _error, finding) => {
      void client.invalidateQueries({ queryKey: ['findings', pr] })
      void client.invalidateQueries({ queryKey: ['pr', pr] })
      void client.invalidateQueries({ queryKey: eventsKey(finding.key) })
      void client.invalidateQueries({ queryKey: activityKey(pr) })
    },
  })
}
