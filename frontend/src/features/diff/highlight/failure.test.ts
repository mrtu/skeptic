import { describe, expect, it, vi } from 'vitest'
import type { Hunk } from '../types'
import { highlightFile } from './highlightFile'

// A parser chunk that fails to load (a deploy that replaced it, a network error) leaves the file plain
vi.mock('./languages', async (actual) => ({
  ...(await actual<typeof import('./languages')>()),
  loadParser: vi.fn(() => Promise.reject(new Error('chunk failed'))),
}))

const hunk: Hunk = {
  baseStart: 0,
  baseCount: 0,
  headStart: 1,
  headCount: 1,
  lines: [{ kind: 'ADDED', headLine: 1, text: 'int a;' }],
}

describe('highlightFile when the parser cannot load', () => {
  it('says failed, and colours nothing', async () => {
    expect(await highlightFile([hunk], { path: 'A.java', change: 'ADDED' })).toEqual({
      status: 'failed',
    })
  })
})
