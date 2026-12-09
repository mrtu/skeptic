import type { Severity } from './api'
import { LINE_MAX, TITLE_MAX } from './limits'

/**
 * A finding in the skill's fields (DESIGN §7.8): the heading's title and the Where, What, Failure and Rule
 * lines. Each is one line. Failure may be blank only for a nitpick.
 */
export interface SkillFields {
  title: string
  where: string
  what: string
  failure: string
  rule: string
}

export const FIELD_NAMES = ['title', 'where', 'what', 'failure', 'rule'] as const
export type FieldName = (typeof FIELD_NAMES)[number]

export const FIELD_LABELS: Record<FieldName, string> = {
  title: 'Title',
  where: 'Where',
  what: 'What',
  failure: 'Failure',
  rule: 'Rule',
}

export const EMPTY_FIELDS: SkillFields = { title: '', where: '', what: '', failure: '', rule: '' }

const LABEL_OF: Record<string, FieldName> = {
  Where: 'where',
  What: 'what',
  Failure: 'failure',
  Rule: 'rule',
}

/**
 * The Where, What, Failure and Rule values of a finding's block in the review file (`Finding.body`), as the
 * skill writes them: `- **Where:** value`, or with a `*` bullet (F14-1). A field the block does not have is
 * blank. The body is untrusted, and
 * the values only ever fill form inputs.
 */
export function fieldsOf(title: string, body: string | undefined): SkillFields {
  const fields: SkillFields = { ...EMPTY_FIELDS, title }
  for (const line of (body ?? '').split(/\r?\n/)) {
    const match = /^\s*[-*]\s+\*\*(Where|What|Failure|Rule):\*\*\s?(.*)$/.exec(line)
    if (!match) continue
    const name = LABEL_OF[match[1]]
    if (fields[name] === '') fields[name] = match[2].trim()
  }
  return fields
}

/** The fields trimmed, as they would be sent. */
export function trimmed(fields: SkillFields): SkillFields {
  return {
    title: fields.title.trim(),
    where: fields.where.trim(),
    what: fields.what.trim(),
    failure: fields.failure.trim(),
    rule: fields.rule.trim(),
  }
}

/**
 * Why the fields can't be sent, one line each, or none. Title, Where, What and Rule are required, and Failure
 * too unless the finding is a nitpick. No value may hold a line break. With `only`, just those fields are
 * checked: an edit sends only the fields it changes, so a field the block never had is not asked for (F14-1).
 */
export function problems(
  fields: SkillFields,
  severity: Severity,
  only?: readonly FieldName[],
): string[] {
  const values = trimmed(fields)
  const found: string[] = []
  for (const name of FIELD_NAMES) {
    if (only && !only.includes(name)) continue
    const value = values[name]
    const optional = name === 'failure' && severity === 'NIT'
    if (value === '' && !optional) found.push(`${FIELD_LABELS[name]} is required`)
    if (/[\r\n]/.test(value)) found.push(`${FIELD_LABELS[name]} must be one line`)
    const max = name === 'title' ? TITLE_MAX : LINE_MAX
    if (value.length > max) found.push(`${FIELD_LABELS[name]} is longer than ${max} characters`)
  }
  return found
}

/** The fields that differ from `before`, trimmed. Empty when nothing changed. */
export function changed(before: SkillFields, after: SkillFields): Partial<SkillFields> {
  const was = trimmed(before)
  const now = trimmed(after)
  const diff: Partial<SkillFields> = {}
  for (const name of FIELD_NAMES) {
    if (now[name] !== was[name]) diff[name] = now[name]
  }
  return diff
}

/** The fields to send: blank Failure left out (a nitpick's). */
export function payload(fields: SkillFields): Omit<SkillFields, 'failure'> & { failure?: string } {
  const values = trimmed(fields)
  const { failure, ...rest } = values
  return failure === '' ? rest : { ...rest, failure }
}

/** A Where line for a selection in the diff, as the skill writes it: `` `path:start-end` ``. */
export function whereOf(path: string, start: number, end: number): string {
  return `\`${path}:${start === end ? start : `${start}-${end}`}\``
}
