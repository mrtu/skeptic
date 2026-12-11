/// <reference types="node" />
import { render } from '@testing-library/react'
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { COLOURS, type Theme } from '../../../styles/tokens'
import type { Hunk } from '../types'
import { CodeText } from './CodeText'
import { clearHighlightCache, highlightFile } from './highlightFile'
import { inSlices, SLICE_MS } from './scheduler'
import { MAX_SOURCE_BYTES, MAX_SOURCE_LINES, readSource, tooLarge } from './source'

vi.mock('./source', async (actual) => ({
  ...(await actual<typeof import('./source')>()),
  readSource: vi.fn(),
}))

const read = vi.mocked(readSource)

describe('the syntax colours', () => {
  const css = readFileSync(
    resolve(process.cwd(), 'src/features/diff/highlight/highlight.css'),
    'utf8',
  )
  function block(selector: string): Record<string, string> {
    const start = css.indexOf(selector)
    if (start < 0) throw new Error(`No block ${selector}`)
    const body = css.slice(css.indexOf('{', start) + 1, css.indexOf('}', start))
    return Object.fromEntries(
      [...body.matchAll(/--sk-syntax-([a-z-]+):\s*(#[0-9a-f]{6});/g)].map((m) => [m[1], m[2]]),
    )
  }
  const BLOCKS: [string, Theme][] = [
    [':root {', 'light'],
    [":root:not([data-theme='light'])", 'dark'],
    [":root[data-theme='light']", 'light'],
    [":root[data-theme='dark']", 'dark'],
  ]

  function channel(hex: string, at: number): number {
    const c = parseInt(hex.slice(at, at + 2), 16) / 255
    return c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4
  }
  const luminance = (hex: string) =>
    0.2126 * channel(hex, 1) + 0.7152 * channel(hex, 3) + 0.0722 * channel(hex, 5)
  function over(colour: string, base: string): string {
    if (colour.length === 7) return colour
    const alpha = parseInt(colour.slice(7, 9), 16) / 255
    const mix = (at: number) =>
      Math.round(
        parseInt(colour.slice(at, at + 2), 16) * alpha +
          parseInt(base.slice(at, at + 2), 16) * (1 - alpha),
      )
        .toString(16)
        .padStart(2, '0')
    return `#${mix(1)}${mix(3)}${mix(5)}`
  }
  function contrast(a: string, b: string): number {
    const [hi, lo] = [luminance(a), luminance(b)].sort((x, y) => y - x)
    return (hi + 0.05) / (lo + 0.05)
  }

  it('has the same colours in the blocks of one theme, and every class has its token', () => {
    expect(block(BLOCKS[0][0])).toEqual(block(BLOCKS[2][0]))
    expect(block(BLOCKS[1][0])).toEqual(block(BLOCKS[3][0]))
    expect(Object.keys(block(BLOCKS[0][0]))).toEqual(Object.keys(block(BLOCKS[1][0])))
    for (const name of Object.keys(block(BLOCKS[0][0]))) {
      expect(css).toContain(`var(--sk-syntax-${name})`)
    }
    // Every class the engine gives is styled
    const engine = readFileSync(
      resolve(process.cwd(), 'src/features/diff/highlight/engine.ts'),
      'utf8',
    )
    for (const [cls] of engine.matchAll(/tok-[a-z]+/g)) expect(css).toContain(`.${cls}`)
  })

  it.each(['light', 'dark'] as Theme[])(
    'meets AA on the plain, added and removed lines in %s',
    (theme) => {
      const colours = block(theme === 'light' ? ':root {' : ":root[data-theme='dark']")
      const c = COLOURS[theme]
      const backgrounds = [c.bg, c['bg-subtle'], c['diff-add-bg'], c['diff-del-bg']].map((b) =>
        over(b.toLowerCase(), c.bg.toLowerCase()),
      )
      const failures: string[] = []
      for (const [name, colour] of Object.entries(colours)) {
        for (const background of backgrounds) {
          const ratio = contrast(colour, background)
          if (ratio < 4.5) failures.push(`${name} on ${background}: ${ratio.toFixed(2)}`)
        }
      }
      expect(Object.keys(colours).length).toBeGreaterThanOrEqual(7)
      expect(failures).toEqual([])
    },
  )
})

describe('CodeText', () => {
  it('puts each run in a span with its class, and the rest as text', () => {
    const { container } = render(
      <code>
        <CodeText
          text="int x = 1;"
          line={{
            text: 'int x = 1;',
            tokens: [
              [0, 3, 'tok-keyword'],
              [8, 9, 'tok-constant'],
            ],
          }}
        />
      </code>,
    )
    const code = container.querySelector('code')!
    expect(code.innerHTML).toBe(
      '<span class="tok-keyword">int</span> x = <span class="tok-constant">1</span>;',
    )
    expect(code.textContent).toBe('int x = 1;')
  })

  it('keeps hostile text as text inside the spans', () => {
    const text = '"<script>window.__x=1</script>" ‮<img src=x onerror=alert(1)>'
    const { container } = render(
      <code>
        <CodeText text={text} line={{ text, tokens: [[0, 31, 'tok-string']] }} />
      </code>,
    )
    const code = container.querySelector('code')!
    expect(code.querySelector('script, img')).toBeNull()
    expect(code.textContent).toBe(text)
    expect(code.querySelector('.tok-string')!.textContent).toBe('"<script>window.__x=1</script>"')
  })

  it('leaves a line plain whose parsed text differs, or whose runs do not fit', () => {
    const plain = (text: string, line: Parameters<typeof CodeText>[0]['line']) =>
      render(
        <code>
          <CodeText text={text} line={line} />
        </code>,
      ).container.querySelector('code')!.innerHTML
    expect(plain('int y;', { text: 'int x;', tokens: [[0, 3, 'tok-keyword']] })).toBe('int y;')
    expect(plain('int', { text: 'int', tokens: [[0, 9, 'tok-keyword']] })).toBe('int')
    expect(
      plain('int x', {
        text: 'int x',
        tokens: [
          [0, 3, 'a'],
          [2, 4, 'b'],
        ],
      }),
    ).toBe('int x')
    // The diff's line may keep a carriage return the parse dropped
    expect(plain('int\r', { text: 'int', tokens: [[0, 3, 'tok-keyword']] })).toBe(
      '<span class="tok-keyword">int</span>\r',
    )
  })
})

describe('the scheduler', () => {
  it('runs a task in slices until it says it is done, one task after another', async () => {
    const order: string[] = []
    let calls = 0
    const first = inSlices((until, now) => {
      calls++
      order.push('first')
      // Uses up the slice each time, three times over
      while (now() < until);
      return calls === 3
    })
    const second = inSlices(() => {
      order.push('second')
      return true
    })
    await Promise.all([first, second])
    expect(order).toEqual(['first', 'first', 'first', 'second'])
  })

  it('gives a slice at most its time', async () => {
    // A still clock: the slice is the gap between now and its end, whatever the machine's load
    const clock = vi.spyOn(performance, 'now').mockReturnValue(1000)
    let slice = 0
    try {
      await inSlices((until, now) => {
        slice = until - now()
        return true
      })
    } finally {
      clock.mockRestore()
    }
    expect(slice).toBeGreaterThan(0)
    expect(slice).toBeLessThanOrEqual(SLICE_MS)
  })

  it('rejects a task that throws, and carries on with the next', async () => {
    const failing = inSlices(() => {
      throw new Error('boom')
    })
    const next = inSlices(() => true)
    await expect(failing).rejects.toThrow('boom')
    await expect(next).resolves.toBeUndefined()
  })
})

describe('tooLarge', () => {
  it('bounds a file at 512 KiB in UTF-8 and at 20,000 lines', () => {
    expect(tooLarge('a'.repeat(MAX_SOURCE_BYTES))).toBe(false)
    expect(tooLarge('a'.repeat(MAX_SOURCE_BYTES + 1))).toBe(true)
    // Two bytes each: half as many characters are over the bound
    expect(tooLarge('é'.repeat(MAX_SOURCE_BYTES / 2 + 1))).toBe(true)
    expect(tooLarge('é'.repeat(MAX_SOURCE_BYTES / 2))).toBe(false)
    expect(tooLarge('x\n'.repeat(MAX_SOURCE_LINES - 1) + 'x')).toBe(false)
    expect(tooLarge('x\n'.repeat(MAX_SOURCE_LINES) + 'x')).toBe(true)
  })
})

function javaHunk(): Hunk {
  return {
    baseStart: 2,
    baseCount: 2,
    headStart: 2,
    headCount: 2,
    lines: [
      { kind: 'CONTEXT', baseLine: 2, headLine: 2, text: '  int x = 1;' },
      { kind: 'REMOVED', baseLine: 3, text: '  int y = 2;' },
      { kind: 'ADDED', headLine: 3, text: '  int z = 3;' },
    ],
  }
}

const SOURCE = {
  path: 'A.java',
  change: 'MODIFIED' as const,
  head: 'h1',
  mergeBase: 'b1',
}

describe('highlightFile', () => {
  beforeEach(() => {
    clearHighlightCache()
    read.mockReset()
  })
  afterEach(() => read.mockReset())

  it('reads each side at its commit and colours the hunks lines from the whole file', async () => {
    read.mockImplementation(async (sha) => ({
      kind: 'text',
      text:
        sha === 'h1'
          ? 'class A {\n  int x = 1;\n  int z = 3;\n}'
          : 'class A {\n  int x = 1;\n  int y = 2;\n}',
    }))
    const result = await highlightFile([javaHunk()], SOURCE)
    expect(result.status).toBe('done')
    expect(read.mock.calls.sort()).toEqual([
      ['b1', 'A.java'],
      ['h1', 'A.java'],
    ])
    expect(result.head?.get(3)).toEqual({
      text: '  int z = 3;',
      tokens: [
        [2, 5, 'tok-keyword'],
        [10, 11, 'tok-constant'],
      ],
    })
    expect(result.base?.get(3)?.text).toBe('  int y = 2;')
    // Only the hunk's lines
    expect([...result.head!.keys()]).toEqual([2, 3])
  })

  it('reads the base at its old path for a renamed file', async () => {
    read.mockResolvedValue({ kind: 'text', text: 'class A {\n  int x = 1;\n  int y = 2;\n}' })
    await highlightFile([javaHunk()], { ...SOURCE, change: 'RENAMED', basePath: 'Old.java' })
    expect(read).toHaveBeenCalledWith('b1', 'Old.java')
    expect(read).toHaveBeenCalledWith('h1', 'A.java')
  })

  it('parses the same blob once, for another diff of it too', async () => {
    read.mockResolvedValue({ kind: 'text', text: 'class A {\n  int x = 1;\n  int y = 2;\n}' })
    const hunks = [javaHunk()]
    expect(highlightFile(hunks, SOURCE)).toBe(highlightFile(hunks, SOURCE))
    await highlightFile(hunks, SOURCE)
    // A refetched diff: new hunks, the same commits
    await highlightFile([javaHunk()], SOURCE)
    expect(read).toHaveBeenCalledTimes(2)
  })

  it('leaves a file plain when a side is too large', async () => {
    read.mockImplementation(async (sha) =>
      sha === 'h1' ? { kind: 'large' } : { kind: 'text', text: 'class A {}' },
    )
    expect(await highlightFile([javaHunk()], SOURCE)).toEqual({ status: 'large' })
  })

  it('parses the hunks alone when a side cannot be read, and reads it again next time', async () => {
    read.mockResolvedValue(undefined)
    const result = await highlightFile([javaHunk()], SOURCE)
    expect(result.status).toBe('done')
    expect(result.head?.get(3)?.tokens).toContainEqual([2, 5, 'tok-keyword'])
    expect(result.base?.get(3)?.text).toBe('  int y = 2;')
    await highlightFile([javaHunk()], SOURCE)
    expect(read).toHaveBeenCalledTimes(4)
  })

  it('parses the hunks alone without commits, and reads nothing', async () => {
    const result = await highlightFile([javaHunk()], { path: 'A.java', change: 'MODIFIED' })
    expect(result.status).toBe('done')
    expect(result.head?.get(2)?.tokens).toContainEqual([2, 5, 'tok-keyword'])
    expect(read).not.toHaveBeenCalled()
  })

  it('reads no base for an added file', async () => {
    read.mockResolvedValue({ kind: 'text', text: 'int a;' })
    const hunk: Hunk = {
      baseStart: 0,
      baseCount: 0,
      headStart: 1,
      headCount: 1,
      lines: [{ kind: 'ADDED', headLine: 1, text: 'int a;' }],
    }
    const result = await highlightFile([hunk], { ...SOURCE, change: 'ADDED' })
    expect(read).toHaveBeenCalledTimes(1)
    expect(read).toHaveBeenCalledWith('h1', 'A.java')
    expect(result.head?.get(1)?.tokens).toEqual([[0, 3, 'tok-keyword']])
  })

  it('says off for a language it does not colour', async () => {
    expect(await highlightFile([javaHunk()], { ...SOURCE, path: 'A.kt' })).toEqual({
      status: 'off',
    })
    expect(read).not.toHaveBeenCalled()
  })

  it('keeps the latest 200 sides, forgetting the oldest', async () => {
    read.mockResolvedValue({ kind: 'text', text: 'class A {\n  int x = 1;\n  int y = 2;\n}' })
    const at = (n: number) => ({ path: 'A.java', change: 'MODIFIED' as const, head: `h${n}` })
    const hunk: Hunk = { ...javaHunk(), baseCount: 0 }
    for (let n = 0; n <= 200; n++) await highlightFile([hunk], at(n))
    expect(read).toHaveBeenCalledTimes(201)
    // The newest is still there, the first is read again
    await highlightFile([hunk], at(200))
    expect(read).toHaveBeenCalledTimes(201)
    await highlightFile([hunk], at(0))
    expect(read).toHaveBeenCalledTimes(202)
  })
})
