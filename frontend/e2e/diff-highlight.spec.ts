import { mkdirSync } from 'node:fs'
import { join } from 'node:path'
import { expect, test, type Locator, type Page } from '@playwright/test'
import { collectServerErrors } from './server-errors'
import { collectViolations } from './violations'

// A security check must pass every run: no retry may hide a violation (wave UXb review, CO-7)
test.describe.configure({ retries: 0 })

// UX-14: syntax colours in the stacked diff, on the 40-file mock PR of src/mocks/diff.ts (Java files, with the head
// and merge-base served by /api/code). A fetch wrapper installed before the app loads adds a TypeScript file and makes
// one Java file too large to colour, so the shared mocks stay as they are. Screenshots go to $UX14_SHOTS when set.
const PR = 18340
const HEAD = 'c0ffee0000000000000000000000000000018340'
const BASE = 'ba5e000000000000000000000000000000018340'
const DIR = 'polymon/src/main/java/io/netspring/polymon'
const ZONE_FILE = `${DIR}/experiments/Experiment00Service.java`
const ZONE_FINDING = 'Missing org scope on experiment lookup'
const LARGE = `${DIR}/handlers/Experiment01Service.java`
const TS = 'frontend/src/features/sample/SampleCard.tsx'
const FAR_FINDING = 'Name the constant'

type Theme = 'light' | 'dark'
const THEMES: Theme[] = ['light', 'dark']

/** The computed colours of two token classes in each theme: GitHub's palette, from highlight.css. */
const KEYWORD: Record<Theme, string> = { light: 'rgb(207, 34, 46)', dark: 'rgb(255, 123, 114)' }
const STRING: Record<Theme, string> = { light: 'rgb(10, 48, 105)', dark: 'rgb(165, 214, 255)' }

const TS_BASE = [
  "import { useState } from 'react'",
  '',
  'interface Props {',
  '  title: string',
  '}',
  '',
  '/* A card with a counter */',
  'export function SampleCard({ title }: Props) {',
  '  const [count, setCount] = useState(0)',
  '  return <div className="card">{title}</div>',
  '}',
]
const TS_HEAD = [
  "import { useState } from 'react'",
  '',
  'interface Props {',
  '  title: string',
  '  limit?: number',
  '}',
  '',
  '/* A card with a counter */',
  'export function SampleCard({ title, limit = 10 }: Props) {',
  '  const [count, setCount] = useState(0)',
  '  const done = count >= limit // stops at the limit',
  '  return (',
  '    <button className="card" disabled={done} onClick={() => setCount(count + 1)}>',
  '      {`${title}: ${count}`}',
  '    </button>',
  '  )',
  '}',
]

/** Adds the TypeScript file to the PR and makes LARGE too large to colour, before the app loads. */
async function installExtras(page: Page) {
  await page.addInitScript(
    ({ pr, head, base, ts, large, tsBase, tsHead }) => {
      const real = window.fetch.bind(window)
      const json = (body: unknown) =>
        new Response(JSON.stringify(body), { headers: { 'Content-Type': 'application/json' } })
      const index = { commit: head, state: 'NOT_INDEXED' }
      // One hunk over the whole file: lines 1-4 and the closing brace kept, the rest changed
      const lines = [
        ...[1, 2, 3, 4].map((n) => ({
          kind: 'CONTEXT',
          baseLine: n,
          headLine: n,
          text: tsBase[n - 1],
        })),
        { kind: 'ADDED', headLine: 5, text: tsHead[4] },
        ...[5, 6, 7].map((n) => ({
          kind: 'CONTEXT',
          baseLine: n,
          headLine: n + 1,
          text: tsBase[n - 1],
        })),
        { kind: 'REMOVED', baseLine: 8, text: tsBase[7] },
        { kind: 'ADDED', headLine: 9, text: tsHead[8] },
        { kind: 'CONTEXT', baseLine: 9, headLine: 10, text: tsBase[8] },
        { kind: 'REMOVED', baseLine: 10, text: tsBase[9] },
        ...[11, 12, 13, 14, 15, 16].map((n) => ({
          kind: 'ADDED',
          headLine: n,
          text: tsHead[n - 1],
        })),
        { kind: 'CONTEXT', baseLine: 11, headLine: 17, text: tsBase[10] },
      ]
      window.fetch = async (input, init) => {
        const url = new URL(
          typeof input === 'string' ? input : input instanceof URL ? input.href : input.url,
          location.href,
        )
        const method = (
          init?.method ?? (input instanceof Request ? input.method : 'GET')
        ).toUpperCase()
        if (method !== 'GET') return real(input, init)
        const path = url.searchParams.get('path')
        if (url.pathname === `/api/prs/${pr}/files`) {
          const files = (await (await real(input, init)).json()) as unknown[]
          return json([
            ...files,
            {
              path: ts,
              change: 'MODIFIED',
              additions: 8,
              deletions: 2,
              binary: false,
              layer: 'frontend',
              viewed: false,
            },
          ])
        }
        if (url.pathname === `/api/prs/${pr}/diff` && path === ts) {
          return json({
            path: ts,
            change: 'MODIFIED',
            binary: false,
            mergeBase: base,
            head,
            hunks: [{ baseStart: 1, baseCount: 11, headStart: 1, headCount: 17, lines }],
          })
        }
        if (url.pathname.startsWith('/api/code/') && url.pathname.endsWith('/file')) {
          const sha = url.pathname.split('/')[3]
          if (path === ts) {
            return json({
              commit: sha,
              path,
              binary: false,
              content: (sha === head ? tsHead : tsBase).join('\n'),
              index,
            })
          }
          if (path === large) {
            return json({ commit: sha, path, binary: false, tooLarge: true, index })
          }
        }
        return real(input, init)
      }
    },
    { pr: PR, head: HEAD, base: BASE, ts: TS, large: LARGE, tsBase: TS_BASE, tsHead: TS_HEAD },
  )
}

/**
 * Records, at the first moment a diff line is in the DOM, the highlight state of its table and how many token spans
 * the page holds, and the times the first line and the first token appeared.
 */
async function watchFirstPaint(page: Page) {
  await page.addInitScript(() => {
    const record: Record<string, unknown> = {}
    ;(window as unknown as { __paint: Record<string, unknown> }).__paint = record
    new MutationObserver(() => {
      const cell = document.querySelector('td.code')
      if (cell && record.firstLine === undefined) {
        record.firstLine = performance.now()
        record.state = cell.closest('table')?.getAttribute('data-highlight')
        record.tokens = document.querySelectorAll('td.code span[class^="tok-"]').length
      }
      if (record.firstToken === undefined && document.querySelector('span[class^="tok-"]')) {
        record.firstToken = performance.now()
      }
    }).observe(document, { childList: true, subtree: true, attributes: true })
  })
}

async function open(page: Page, theme: Theme) {
  await page.emulateMedia({ colorScheme: theme })
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto(`/prs/${PR}`)
  await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
}

const card = (page: Page, path: string) => page.locator(`section.file-diff[data-path="${path}"]`)
/** The first file of the stack with its diff shown (the files are sorted by path, and viewed ones start collapsed). */
const firstShown = (page: Page) => page.locator('section.file-diff:has(table.light-diff)').first()

/**
 * Brings a file into view until its table says `state`: mounting the files above it changes their heights, so one
 * scroll can land short of a far file.
 */
async function scrollUntil(file: Locator, state: string) {
  await expect(async () => {
    await file.scrollIntoViewIfNeeded()
    await expect(file.locator('table.light-diff')).toHaveAttribute('data-highlight', state, {
      timeout: 1000,
    })
  }).toPass({ timeout: 20_000 })
}

/** Jumps to a finding from the findings pane, as a reviewer does (FIX-31), and returns its zone row. */
async function jumpTo(page: Page, title: string) {
  await page.locator('.finding-row', { hasText: title }).locator('.finding-row-button').click()
  const zone = page.locator('tr.light-diff-zone', { hasText: title })
  await expect(zone).toBeInViewport({ timeout: 15_000 })
  return zone
}

/** The diff pane with `target` scrolled to its top, or its middle, saved to $UX14_SHOTS when set. */
async function shot(target: Locator, name: string, block: 'start' | 'center' = 'start') {
  const dir = process.env.UX14_SHOTS
  if (!dir) return
  mkdirSync(dir, { recursive: true })
  await target.evaluate((el, at) => el.scrollIntoView({ block: at }), block)
  await target.page().waitForTimeout(300)
  await target
    .page()
    .locator('[data-scroll-root]')
    .first()
    .screenshot({ path: join(dir, name) })
}

for (const theme of THEMES) {
  test(`the diff shows plain first, then colours the files in view, in ${theme}`, async ({
    page,
  }) => {
    const violations = await collectViolations(page)
    const serverErrors = collectServerErrors(page)
    await watchFirstPaint(page)
    await open(page, theme)

    const first = firstShown(page)
    await expect(first.locator('table.light-diff')).toBeVisible()
    await expect(first.locator('table.light-diff')).toHaveAttribute('data-highlight', 'done')

    // First paint was not held for the parser: the lines were there, plain, before any colour
    const paint = await page.evaluate(
      () => (window as unknown as { __paint: Record<string, number | string> }).__paint,
    )
    expect(paint.state).toBe('pending')
    expect(paint.tokens).toBe(0)
    expect(Number(paint.firstToken)).toBeGreaterThan(Number(paint.firstLine))
    console.log(
      `UX-14 ${theme}: first line at ${Math.round(Number(paint.firstLine))} ms, first colour ${Math.round(
        Number(paint.firstToken) - Number(paint.firstLine),
      )} ms later`,
    )

    // GitHub's colours, in this theme
    await expect(first.locator('td.code .tok-keyword').first()).toHaveCSS('color', KEYWORD[theme])
    // Every file in view gets its colours
    await expect
      .poll(() =>
        page.evaluate(() => {
          const pane = document.querySelector('[data-scroll-root]') ?? document.documentElement
          const view = pane.getBoundingClientRect()
          return [...document.querySelectorAll('table.light-diff')]
            .filter((t) => {
              const box = t.getBoundingClientRect()
              return box.bottom > view.top && box.top < view.bottom
            })
            .map((t) => t.getAttribute('data-highlight'))
        }),
      )
      .toEqual(expect.arrayContaining(['done']))
    const states = await page.evaluate(() =>
      [...document.querySelectorAll('table.light-diff')]
        .filter((t) => {
          const box = t.getBoundingClientRect()
          return box.bottom > 0 && box.top < innerHeight
        })
        .map((t) => t.getAttribute('data-highlight')),
    )
    expect(states.length).toBeGreaterThan(0)
    expect(states.every((s) => s === 'done' || s === 'large')).toBe(true)

    await shot(first, `java-${theme}.png`)

    // A jump to a finding lands on its zone, which still sits under its line, in a coloured hunk
    const zone = await jumpTo(page, ZONE_FINDING)
    const file = card(page, ZONE_FILE)
    await expect(file.locator('table.light-diff')).toHaveAttribute('data-highlight', 'done')
    const above = zone.locator('xpath=preceding-sibling::tr[1]')
    await expect(above.locator('span[class^="tok-"]').first()).toBeVisible()
    await expect(page.getByText('could not be shown')).toHaveCount(0)
    await shot(zone, `zone-${theme}.png`, 'center')

    expect(serverErrors).toEqual([])
    expect(await violations()).toEqual([])
  })

  test(`a TypeScript file is coloured and a large one stays plain, in ${theme}`, async ({
    page,
  }) => {
    const violations = await collectViolations(page)
    const serverErrors = collectServerErrors(page)
    await installExtras(page)
    await open(page, theme)

    const large = card(page, LARGE)
    await scrollUntil(large, 'large')
    await expect(large.getByText('Not coloured: too large')).toBeVisible()
    await expect(large.locator('td.code span')).toHaveCount(0)
    await shot(large, `large-${theme}.png`)

    const ts = card(page, TS)
    await scrollUntil(ts, 'done')
    const table = ts.locator('table.light-diff')
    // Lines only the whole file explains are coloured too: a removed line from the base, JSX and a template
    await expect(table.locator('td.code .tok-keyword', { hasText: 'interface' })).toHaveCSS(
      'color',
      KEYWORD[theme],
    )
    await expect(table.locator('td.code .tok-string', { hasText: '"card"' }).first()).toHaveCSS(
      'color',
      STRING[theme],
    )
    await expect(table.locator('td.code .tok-tag', { hasText: 'button' }).first()).toBeVisible()
    await expect(table.locator('td.code .tok-comment', { hasText: 'stops at' })).toBeVisible()
    await expect(
      table.locator('tr.removed td.code .tok-tag', { hasText: 'div' }).first(),
    ).toBeVisible()
    // The text is the line, whatever the spans
    await expect(table.locator('tr.added td.code', { hasText: 'limit?' })).toHaveText(
      '  limit?: number',
    )
    await shot(ts, `ts-${theme}.png`)

    expect(serverErrors).toEqual([])
    expect(await violations()).toEqual([])
  })
}

test('a jump to a far finding lands on its zone in a coloured file, and scrolling stays smooth', async ({
  page,
}) => {
  const violations = await collectViolations(page)
  const serverErrors = collectServerErrors(page)
  await open(page, 'light')
  await expect(firstShown(page).locator('table.light-diff')).toHaveAttribute(
    'data-highlight',
    'done',
  )

  // The reveal (FIX-31): the finding's zone comes into view, and its file colours as it does
  const zone = await jumpTo(page, FAR_FINDING)
  const far = page.locator('section.file-diff', { has: zone })
  await expect(far.locator('table.light-diff')).toHaveAttribute('data-highlight', 'done')
  await expect(far.locator('tr.light-diff-line.flash')).not.toHaveCount(0)
  await expect(page.getByText('could not be shown')).toHaveCount(0)

  // Scroll the whole stack: no slice of colouring holds the main thread past a long task
  await page.evaluate(async () => {
    const pane = document.querySelector('[data-scroll-root]') ?? document.scrollingElement!
    pane.scrollTop = 0
    for (let i = 0; i < 60; i++) {
      pane.scrollTop += 600
      await new Promise((resolve) => setTimeout(resolve, 50))
    }
  })
  const slices = await page.evaluate(() =>
    performance.getEntriesByName('skeptic:highlight-slice').map((e) => e.duration),
  )
  expect(slices.length).toBeGreaterThan(0)
  const longest = Math.max(...slices)
  const total = slices.reduce((a, b) => a + b, 0)
  console.log(
    `UX-14 slices: ${slices.length}, longest ${longest.toFixed(1)} ms, total ${total.toFixed(0)} ms`,
  )
  expect(longest).toBeLessThan(50)

  expect(serverErrors).toEqual([])
  expect(await violations()).toEqual([])
})
