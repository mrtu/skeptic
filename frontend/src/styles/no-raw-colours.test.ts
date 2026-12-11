/// <reference types="node" />
import { readdirSync, readFileSync } from 'node:fs'
import { join, resolve } from 'node:path'
import { describe, expect, it } from 'vitest'

// Components use tokens only (UX §1.3). tokens.css, tokens.ts and features/diff/highlight/highlight.css (the syntax palette) are where the colours live, so they are not here
const SRC = resolve(process.cwd(), 'src')

function filesUnder(dir: string): string[] {
  return readdirSync(join(SRC, dir), { recursive: true, encoding: 'utf8' })
    .filter((name) => /\.(css|tsx?)$/.test(name) && !/\.test\.tsx?$/.test(name))
    .map((name) => join(dir, name))
}

const FILES = [
  'features/diff/diff.css',
  'features/code/code.css',
  'styles/base.css',
  'styles/shell.css',
  'styles/legacy.css',
  ...filesUnder('ui'),
]

// A CSS colour of 3, 4, 6 or 8 hex digits. `#18315`, a PR number, has 5 and is not one
const HEX = /#(?:[0-9a-fA-F]{8}|[0-9a-fA-F]{6}|[0-9a-fA-F]{3,4})\b/g

describe('no raw colours', () => {
  it('covers the primitives', () => {
    expect(FILES).toContain(join('ui', 'ui.css'))
    expect(FILES).toContain(join('ui', 'Badge.tsx'))
  })

  it.each(FILES)('%s has no hex colour', (name) => {
    const text = readFileSync(join(SRC, name), 'utf8')
    expect(text.match(HEX) ?? []).toEqual([])
  })
})
