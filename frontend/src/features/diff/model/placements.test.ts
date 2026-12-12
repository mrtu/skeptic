import { describe, expect, it } from 'vitest'
import type { Hunk } from '../types'
import { editorZones, languageOf } from './placements'
import { annotation, linesTarget } from '../../annotations/testing'
import type { ZoneItem } from './zones'

const thread = (id: string): ZoneItem => ({
  id,
  annotation: annotation({ kind: 'github-thread', id, targets: [linesTarget('a', 'HEAD', 1)] }),
  target: 0,
  surface: 'zone',
})

// Base 3 removed, head 3 and 4 added: everything after shifts by one
const hunks: Hunk[] = [
  {
    baseStart: 2,
    baseCount: 3,
    headStart: 2,
    headCount: 4,
    lines: [
      { kind: 'CONTEXT', baseLine: 2, headLine: 2, text: '' },
      { kind: 'REMOVED', baseLine: 3, text: '' },
      { kind: 'ADDED', headLine: 3, text: '' },
      { kind: 'ADDED', headLine: 4, text: '' },
      { kind: 'CONTEXT', baseLine: 4, headLine: 5, text: '' },
    ],
  },
]

describe('editorZones', () => {
  it('puts base zones in the original editor in split view', () => {
    const zones = editorZones(
      new Map([
        ['BASE:3', [thread('b')]],
        ['HEAD:4', [thread('h')]],
      ]),
      'split',
      hunks,
    )
    expect(zones.map((z) => [z.editor, z.afterLineNumber, z.items.map((i) => i.id)])).toEqual([
      ['modified', 4, ['h']],
      ['original', 3, ['b']],
    ])
  })

  it('moves base zones to the head line in unified view and merges zones on one line', () => {
    const zones = editorZones(
      new Map([
        ['BASE:4', [thread('b')]],
        ['HEAD:5', [thread('h')]],
        ['BASE:3', [thread('r')]],
      ]),
      'unified',
      hunks,
    )
    expect(zones.map((z) => [z.editor, z.afterLineNumber, z.items.map((i) => i.id)])).toEqual([
      ['modified', 2, ['r']],
      ['modified', 5, ['b', 'h']],
    ])
  })
})

describe('languageOf', () => {
  it.each([
    ['a/B.java', 'java'],
    ['x/y.TSX', 'typescript'],
    ['build.gradle.kts', 'kotlin'],
    ['Makefile', 'plaintext'],
    ['.gitignore', 'plaintext'],
    ['notes.unknown', 'plaintext'],
    ['dir.d/file', 'plaintext'],
  ])('%s is %s', (path, language) => {
    expect(languageOf(path)).toBe(language)
  })
})
