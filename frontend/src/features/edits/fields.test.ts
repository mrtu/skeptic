import { describe, expect, it } from 'vitest'
import { changed, EMPTY_FIELDS, fieldsOf, payload, problems, whereOf } from './fields'

const BODY = [
  '- **Where:** `a/B.java:3-4`',
  '- **Raised:** 2026-12-01 · **Status:** Open',
  '- **What:** It is wrong.',
  '- **Failure:** It fails.',
  '- **Rule:** Correctness',
  '- **What:** A second What line is not the field',
].join('\n')

const FULL = { title: 'T', where: 'w', what: 'x', failure: 'f', rule: 'r' }

describe('skill fields', () => {
  it("reads the fields from a finding's block", () => {
    expect(fieldsOf('Title', BODY)).toEqual({
      title: 'Title',
      where: '`a/B.java:3-4`',
      what: 'It is wrong.',
      failure: 'It fails.',
      rule: 'Correctness',
    })
    expect(fieldsOf('Draft', undefined)).toEqual({ ...EMPTY_FIELDS, title: 'Draft' })
  })

  it('needs every field, Failure only outside nitpicks', () => {
    expect(problems(FULL, 'WARNING')).toEqual([])
    expect(problems({ ...FULL, failure: ' ' }, 'WARNING')).toEqual(['Failure is required'])
    expect(problems({ ...FULL, failure: '' }, 'NIT')).toEqual([])
    expect(problems({ ...FULL, title: '', rule: '' }, 'NIT')).toEqual([
      'Title is required',
      'Rule is required',
    ])
  })

  it('refuses a line break and an over-long value', () => {
    expect(problems({ ...FULL, what: 'a\nb' }, 'NIT')).toEqual(['What must be one line'])
    expect(problems({ ...FULL, title: 'x'.repeat(201) }, 'NIT')).toEqual([
      'Title is longer than 200 characters',
    ])
    expect(problems({ ...FULL, rule: 'x'.repeat(2000) }, 'NIT')).toEqual([])
    expect(problems({ ...FULL, rule: 'x'.repeat(2001) }, 'NIT')).toEqual([
      'Rule is longer than 2000 characters',
    ])
  })

  it('reads fields written with * bullets', () => {
    const starred = [
      '* **Where:** `a/B.java:3-4`',
      '  * **What:** It is wrong.',
      '* **Rule:** Correctness',
    ].join('\n')
    expect(fieldsOf('Title', starred)).toEqual({
      title: 'Title',
      where: '`a/B.java:3-4`',
      what: 'It is wrong.',
      failure: '',
      rule: 'Correctness',
    })
  })

  it('checks only the fields an edit changes when told which', () => {
    // F14-1: a block with no Rule line and no Failure still takes an edit of What
    const partial = { ...FULL, failure: '', rule: '' }
    expect(problems(partial, 'WARNING', ['what'])).toEqual([])
    expect(problems(partial, 'WARNING', [])).toEqual([])
    expect(problems({ ...partial, what: '' }, 'WARNING', ['what'])).toEqual(['What is required'])
    expect(problems({ ...partial, what: 'a\nb' }, 'WARNING', ['what'])).toEqual([
      'What must be one line',
    ])
    expect(problems(partial, 'WARNING', ['rule'])).toEqual(['Rule is required'])
    expect(problems(partial, 'WARNING')).toEqual(['Failure is required', 'Rule is required'])
  })

  it('sends only what changed, trimmed', () => {
    expect(changed(FULL, { ...FULL, what: ' y ' })).toEqual({ what: 'y' })
    expect(changed(FULL, { ...FULL, title: ' T ' })).toEqual({})
  })

  it("leaves out a nitpick's blank Failure", () => {
    expect(payload({ ...FULL, failure: ' ' })).toEqual({
      title: 'T',
      where: 'w',
      what: 'x',
      rule: 'r',
    })
    expect(payload(FULL)).toEqual(FULL)
  })

  it('writes a Where line for a selection', () => {
    expect(whereOf('a/B.java', 3, 3)).toBe('`a/B.java:3`')
    expect(whereOf('a/B.java', 3, 5)).toBe('`a/B.java:3-5`')
  })
})
