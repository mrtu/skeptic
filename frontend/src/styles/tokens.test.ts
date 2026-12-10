/// <reference types="node" />
import { readFileSync } from 'node:fs'
import { resolve } from 'node:path'
import { describe, expect, it } from 'vitest'
import { COLOURS, TEXT_TOKENS, type Theme } from './tokens'

const css = readFileSync(resolve(process.cwd(), 'src/styles/tokens.css'), 'utf8')

/** The `--sk-*` colour declarations of the block whose selector starts with `selector`. */
function block(selector: string): Record<string, string> {
  const start = css.indexOf(selector)
  if (start < 0) throw new Error(`No block ${selector}`)
  const open = css.indexOf('{', start)
  const close = css.indexOf('}', open)
  const body = css.slice(open + 1, close)
  const out: Record<string, string> = {}
  for (const match of body.matchAll(/--sk-([a-z-]+):\s*(#[0-9a-f]{6}(?:[0-9a-f]{2})?);/g)) {
    out[match[1]] = match[2]
  }
  return out
}

/** The four blocks: the default, the system dark one, and the two explicit choices. */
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

function luminance(hex: string): number {
  return 0.2126 * channel(hex, 1) + 0.7152 * channel(hex, 3) + 0.0722 * channel(hex, 5)
}

/** A colour with alpha (`#rrggbbaa`) painted over an opaque one, as the browser composites it. */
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

/** The WCAG contrast ratio of two opaque colours. */
function contrast(a: string, b: string): number {
  const [hi, lo] = [luminance(a), luminance(b)].sort((x, y) => y - x)
  return (hi + 0.05) / (lo + 0.05)
}

describe('tokens.css', () => {
  it.each(BLOCKS)('%s holds every %s colour token, equal to tokens.ts', (selector, theme) => {
    const expected = Object.fromEntries(
      Object.entries(COLOURS[theme]).map(([name, value]) => [name, value.toLowerCase()]),
    )
    expect(block(selector)).toEqual(expected)
  })

  it('has the spacing, type, radius and row scales of UX §1.2', () => {
    const root = css.slice(css.indexOf(':root {'), css.indexOf('}', css.indexOf(':root {')))
    const spacing = [2, 4, 8, 12, 16, 24, 32]
    spacing.forEach((px, i) => expect(root).toContain(`--sk-space-${i}: ${px}px;`))
    for (const decl of [
      '--sk-text-meta: 12px;',
      '--sk-text-ui: 13px;',
      '--sk-text-prose: 14px;',
      '--sk-text-title: 16px;',
      '--sk-text-page: 20px;',
      '--sk-row-tree: 24px;',
      '--sk-row: 32px;',
      '--sk-row-toolbar: 36px;',
      '--sk-row-header: 44px;',
      '--sk-control: 28px;',
      '--sk-control-sm: 24px;',
      '--sk-radius: 6px;',
      '--sk-radius-chip: 4px;',
      '--sk-radius-pill: 999px;',
    ]) {
      expect(root).toContain(decl)
    }
  })

  it.each(['light', 'dark'] as Theme[])(
    'text tokens meet WCAG AA on --sk-bg and --sk-bg-subtle in %s',
    (theme) => {
      const colours = block(theme === 'light' ? ':root {' : ":root[data-theme='dark']")
      const failures: string[] = []
      for (const token of TEXT_TOKENS) {
        for (const background of ['bg', 'bg-subtle']) {
          const ratio = contrast(colours[token], colours[background])
          if (ratio < 4.5) failures.push(`${token} on ${background}: ${ratio.toFixed(2)}`)
        }
      }
      expect(failures).toEqual([])
    },
  )

  // The diff's changed lines (UX6-10): text and line numbers in --sk-fg on the tinted backgrounds, which are
  // translucent in dark, so composited over --sk-bg first
  it.each(['light', 'dark'] as Theme[])(
    'diff text meets AA on the changed lines in %s',
    (theme) => {
      const c = COLOURS[theme]
      const failures: string[] = []
      for (const tint of ['diff-add-bg', 'diff-add-num', 'diff-del-bg', 'diff-del-num'] as const) {
        const ratio = contrast(c.fg, over(c[tint].toLowerCase(), c.bg.toLowerCase()))
        if (ratio < 4.5) failures.push(`fg on ${tint}: ${ratio.toFixed(2)}`)
      }
      expect(failures).toEqual([])
      // The negative control: the muted text the line numbers used fails on at least one of them
      const muted = ['diff-add-num', 'diff-del-num'].map((tint) =>
        contrast(c['fg-muted'], over(c[tint as 'diff-add-num'].toLowerCase(), c.bg.toLowerCase())),
      )
      expect(Math.min(...muted)).toBeLessThan(4.5)
    },
  )

  it('tooltip and emphasis text meet AA too', () => {
    for (const theme of ['light', 'dark'] as Theme[]) {
      const c = COLOURS[theme]
      expect(contrast(c['tooltip-fg'], c['tooltip-bg'])).toBeGreaterThanOrEqual(4.5)
      expect(contrast(c['fg-on-emphasis'], c['accent-emphasis'])).toBeGreaterThanOrEqual(4.5)
    }
  })
})

// Wave UXb review, U9-5: the previous run, shown while a review runs, is greyed and never faded: opacity would take
// its text below AA (muted text at 0.55 was 2.3:1 in light), a grey filter keeps each colour's luminance
describe('the dimmed previous run', () => {
  const workspace = readFileSync(
    resolve(process.cwd(), 'src/features/workspace/workspace.css'),
    'utf8',
  )
  const rules = [...workspace.matchAll(/([^{}]*\[data-(?:dimmed|previous)\][^{}]*)\{([^}]*)\}/g)]

  it('has its rules', () => {
    expect(rules.length).toBeGreaterThan(0)
  })

  it.each(rules.map((r) => [r[1].trim().replace(/\s+/g, ' '), r[2]]))(
    '%s fades no text',
    (_, body) => {
      const opacity = /opacity:\s*([0-9.]+)/.exec(body)
      expect(opacity === null || Number(opacity[1]) >= 1).toBe(true)
    },
  )
})
