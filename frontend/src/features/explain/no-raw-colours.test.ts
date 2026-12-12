/// <reference types="node" />
import { readdirSync, readFileSync } from 'node:fs'
import { join, resolve } from 'node:path'
import { describe, expect, it } from 'vitest'

// Explain uses tokens only (UX §1.3), as `styles/no-raw-colours.test.ts` checks for the shared code
const DIR = resolve(process.cwd(), 'src/features/explain')
const FILES = readdirSync(DIR).filter((n) => /\.(css|tsx?)$/.test(n) && !/\.test\.tsx?$/.test(n))

const HEX = /#(?:[0-9a-fA-F]{8}|[0-9a-fA-F]{6}|[0-9a-fA-F]{3,4})\b/g
const FUNCTIONS = /\b(?:rgba?|hsla?)\(/g

describe('Explain has no raw colours', () => {
  it('covers its stylesheets', () => {
    expect(FILES).toEqual(expect.arrayContaining(['explain.css', 'entry.css']))
  })

  it.each(FILES)('%s', (name) => {
    const text = readFileSync(join(DIR, name), 'utf8')
    expect(text.match(HEX) ?? []).toEqual([])
    expect(text.match(FUNCTIONS) ?? []).toEqual([])
  })
})
