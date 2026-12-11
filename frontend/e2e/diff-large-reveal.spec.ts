import { expect, test } from '@playwright/test'
import { collectServerErrors } from './server-errors'
import { collectViolations } from './violations'

// A security check must pass every run: no retry may hide a violation (wave UXb review, CO-7)
test.describe.configure({ retries: 0 })

// FIX-31, as on PR 18381: a finding inside a hunk near the end of a file of about 950 lines, the file's diff slow to
// arrive (longer than the four seconds a jump used to wait for its zone), on a cold page. Selecting the finding lands
// on it and never says its lines could not be shown. The 40-file mock PR of src/mocks/diff.ts gains the large file
// and its finding through a fetch wrapper installed before the app loads, so the shared mocks stay as they are
const PR = 18340
const LARGE = 'zz/src/main/java/io/netspring/zz/LargeToolErrors.java'
const KEY = '01JE0DFFLARGEF1X31000000AA'
const TITLE = 'Error mapping drops the cause'
// The hunk: head 808-910, a run of unchanged lines in it, the finding on four of them near its end
const HUNK_START = 808
const FINDING = { start: 900, end: 903 }
const DIFF_DELAY_MS = 5000

test('selecting a finding near the end of a large, slow file lands on it (FIX-31)', async ({
  page,
}) => {
  const violations = await collectViolations(page)
  const serverErrors = collectServerErrors(page)
  await page.addInitScript(
    ({ pr, path, key, title, hunkStart, finding, delay }) => {
      const real = window.fetch.bind(window)
      const line = (n: number) => `        mapError(${n}); // line ${n}`
      const lines = [
        ...[0, 1, 2].map((k) => ({
          kind: 'CONTEXT',
          baseLine: hunkStart + k,
          headLine: hunkStart + k,
          text: line(hunkStart + k),
        })),
        ...Array.from({ length: 10 }, (_, k) => ({
          kind: 'ADDED',
          headLine: hunkStart + 3 + k,
          text: `        mapNew(${k}); // added`,
        })),
        ...Array.from({ length: 90 }, (_, k) => ({
          kind: 'CONTEXT',
          baseLine: hunkStart + 3 + k,
          headLine: hunkStart + 13 + k,
          text: line(hunkStart + 13 + k),
        })),
      ]
      const head = lines.filter((l) => l.kind !== 'REMOVED').length
      const base = lines.filter((l) => l.kind !== 'ADDED').length
      const json = (body: unknown) =>
        new Response(JSON.stringify(body), { headers: { 'Content-Type': 'application/json' } })
      window.fetch = async (input, init) => {
        const url = new URL(
          typeof input === 'string' ? input : input instanceof URL ? input.href : input.url,
          location.href,
        )
        const method = (
          init?.method ?? (input instanceof Request ? input.method : 'GET')
        ).toUpperCase()
        if (method !== 'GET' || !url.pathname.startsWith(`/api/prs/${pr}/`))
          return real(input, init)
        const rest = url.pathname.slice(`/api/prs/${pr}/`.length)
        if (rest === 'diff' && url.searchParams.get('path') === path) {
          await new Promise((resolve) => setTimeout(resolve, delay))
          const answer = await real(input, init)
          const shape = (await answer.json()) as Record<string, unknown>
          return json({
            ...shape,
            path,
            change: 'MODIFIED',
            binary: false,
            hunks: [
              {
                baseStart: hunkStart,
                baseCount: base,
                headStart: hunkStart,
                headCount: head,
                section: 'public Error map(Throwable cause)',
                lines,
              },
            ],
          })
        }
        if (rest === 'files') {
          const files = (await (await real(input, init)).json()) as unknown[]
          return json([
            ...files,
            {
              path,
              change: 'MODIFIED',
              additions: 10,
              deletions: 0,
              binary: false,
              layer: 'polymon',
              viewed: false,
              findingCount: 1,
            },
          ])
        }
        if (rest === 'findings') {
          const findings = (await (await real(input, init)).json()) as Record<string, unknown>[]
          const template = findings[0]
          return json([
            {
              ...template,
              key,
              fileId: `${pr}-S31`,
              severity: 'SUGGESTION',
              title,
              body: 'The cause is lost on the way out.',
              anchors: [
                {
                  ...(template.anchors as Record<string, unknown>[])[0],
                  path,
                  side: 'HEAD',
                  lines: finding,
                },
              ],
            },
            ...findings,
          ])
        }
        return real(input, init)
      }
    },
    {
      pr: PR,
      path: LARGE,
      key: KEY,
      title: TITLE,
      hunkStart: HUNK_START,
      finding: FINDING,
      delay: DIFF_DELAY_MS,
    },
  )

  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto(`/prs/${PR}`)
  await expect(page.locator('section.file-diff')).toHaveCount(41)
  // The large file is the last one stacked, far below the first screen, and not mounted yet: a cold jump
  const card = page.locator(`section.file-diff[data-path="${LARGE}"]`)
  await expect(page.locator('section.file-diff').last()).toHaveAttribute('data-path', LARGE)
  await expect(card.locator('table.light-diff')).toHaveCount(0)

  await page.locator('.finding-row', { hasText: TITLE }).locator('.finding-row-button').click()

  const zone = card.locator(`[data-zone="finding:${KEY}:0"]`)
  await expect(zone).toBeInViewport({ timeout: DIFF_DELAY_MS + 15_000 })
  // The finding's lines sit in a run of unchanged lines that the diff collapses: the jump shows them
  for (let n = FINDING.start; n <= FINDING.end; n++) {
    await expect(card.locator('td.code', { hasText: `line ${n}` })).toHaveCount(1)
  }
  await expect(page.getByText('could not be shown')).toHaveCount(0)
  // Well past the old four seconds and the time the diff took: still no miss
  await page.waitForTimeout(1500)
  await expect(page.getByText('could not be shown')).toHaveCount(0)

  expect(serverErrors).toEqual([])
  expect(await violations()).toEqual([])
})
