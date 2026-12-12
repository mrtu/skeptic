import { expect, test, type Locator, type Page } from '@playwright/test'
import { mkdirSync } from 'node:fs'
import { join } from 'node:path'
import { ANNOTATION_MOCK_ITEMS, HOSTILE_TITLE } from '../src/mocks/annotations'
import { collectServerErrors } from './server-errors'
import { collectViolations } from './violations'

// A security check must pass every run: no retry may hide a violation (wave UXb review, CO-7)
test.describe.configure({ retries: 0 })

// REF-3: the annotation layer of the diff, on the production build under the CSP of contracts/csp.txt, in both themes.
// The forty-file PR 18340 has every kind of annotation on its page (src/mocks/annotations.ts): a finding moved since
// the review, one lost at the head, signals that are gutter marks by default, hostile titles
const PR = 18340

const moved = ANNOTATION_MOCK_ITEMS.find(
  (a) => a.kind === 'finding' && a.targets[0]!.resolved.state === 'MOVED',
)!
const lost = ANNOTATION_MOCK_ITEMS.find(
  (a) => a.kind === 'finding' && a.targets[0]!.resolved.state === 'LOST',
)!
const hostile = ANNOTATION_MOCK_ITEMS.find(
  (a) => a.kind === 'finding' && a.title === HOSTILE_TITLE && a.targets[0]!.resolved.at,
)!
const MOVED_PATH = moved.targets[0]!.resolved.at!.path!
const HOSTILE_PATH = hostile.targets[0]!.resolved.at!.path!
const LOST_PATH = lost.targets[0]!.ref.path!

const SHOTS = process.env.REF3_SHOTS
async function shot(target: Locator | Page, name: string) {
  if (!SHOTS) return
  mkdirSync(SHOTS, { recursive: true })
  await (target as Locator).page?.().waitForTimeout(300)
  await target.screenshot({ path: join(SHOTS, name) })
}

const card = (page: Page, path: string) => page.locator(`section.file-diff[data-path="${path}"]`)

/** Scrolls a card into view until it stays there with its diff: the cards above it grow as they mount. */
async function reach(file: Locator) {
  await expect(async () => {
    await file.scrollIntoViewIfNeeded()
    await expect(file.locator('table.light-diff')).toBeInViewport({ timeout: 1000 })
    await file.page().waitForTimeout(300)
    await expect(file.locator('table.light-diff')).toBeInViewport({ timeout: 200 })
  }).toPass({ timeout: 20_000 })
}

/** Brings a zone or mark into the middle of the pane and keeps it there while the cards around it settle. */
async function centre(target: Locator) {
  await expect(async () => {
    await target.evaluate((el) => el.scrollIntoView({ block: 'center' }))
    await target.page().waitForTimeout(300)
    await expect(target).toBeInViewport({ timeout: 200 })
  }).toPass({ timeout: 20_000 })
}

for (const theme of ['light', 'dark'] as const) {
  test(`zones, gutter marks, stale findings, the filter and tree badges, ${theme} theme`, async ({
    page,
  }) => {
    const violations = await collectViolations(page)
    const serverErrors = collectServerErrors(page)
    const pages: string[] = []
    page.on('request', (request) => {
      if (new URL(request.url()).pathname === `/api/prs/${PR}/annotations`)
        pages.push(`${request.headers()['if-none-match'] ?? '-'}`)
    })
    await page.emulateMedia({ colorScheme: theme })
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.goto(`/prs/${PR}`)
    await expect(page.locator('html')).toHaveAttribute('data-theme', theme)

    // A moved finding sits at its carried lines, labelled, under a coloured line with its gutter mark
    const movedCard = card(page, MOVED_PATH)
    await reach(movedCard)
    const movedZone = movedCard.locator(`[data-zone="finding:${moved.owner.id}:0"]`)
    await expect(movedZone).toBeVisible()
    await expect(movedZone.locator('.ann-state')).toHaveText('moved')
    await expect(movedCard.locator('table.light-diff')).toHaveAttribute('data-highlight', 'done', {
      timeout: 20_000,
    })
    const line = movedZone.locator('xpath=ancestor::tr[1]/preceding-sibling::tr[1]')
    await expect(line.locator('.ann-mark')).toBeVisible()
    await expect(line.locator('span[class^="tok-"]').first()).toBeVisible()
    await centre(movedZone)
    await shot(page.locator('.diff-workspace'), `zones-moved-${theme}.png`)

    // A gutter mark opens its line's annotations as rows
    const mark = movedCard.locator('tr.light-diff-line .ann-mark').first()
    await centre(mark)
    await mark.click()
    await expect(mark).toHaveAttribute('aria-expanded', 'true')
    const peek = movedCard.locator('tr.light-diff-peek').first()
    await expect(peek.locator('.ann-row').first()).toBeVisible()
    await shot(page.locator('.diff-workspace'), `gutter-peek-${theme}.png`)

    // A lost finding sits above its file, labelled
    const lostCard = card(page, LOST_PATH)
    await reach(lostCard)
    const lostList = lostCard.locator('.ann-lost-list')
    await expect(lostList.locator(`[data-zone="finding:${lost.owner.id}:0"]`)).toBeVisible()
    await expect(lostList).toContainText('Lost at this head')
    await centre(lostList)
    await shot(page.locator('.diff-workspace'), `lost-${theme}.png`)

    // The filter: signals as zones, kept in the URL, and a reload keeps them
    expect(await page.locator('[data-zone^="signal:"]').count()).toBe(0)
    await page.locator('.ann-filter > summary').click()
    const panel = page.locator('.ann-filter-panel')
    await expect(panel).toBeVisible()
    await shot(page.locator('.diff-workspace'), `filter-${theme}.png`)
    await panel.locator('tr[data-kind="signal"]').getByRole('button', { name: 'Zone' }).click()
    await expect(page).toHaveURL(/[?&]ann=signal(:|%3A)zone/)
    await expect(page.locator('[data-zone^="signal:"]').first()).toBeAttached()
    await page.reload()
    await expect(page.locator('[data-zone^="signal:"]').first()).toBeAttached({ timeout: 15_000 })
    await page.locator('.ann-filter > summary').click()
    await expect(
      page.locator('tr[data-kind="signal"]').getByRole('button', { name: 'Zone' }),
    ).toHaveAttribute('aria-pressed', 'true')
    await page.locator('.ann-filter > summary').click()

    // Tree badges by kind and severity
    const tree = page.getByRole('tree', { name: 'Files' })
    await expect(tree.locator('.tree-badges').first()).toBeVisible()
    await expect(tree.locator('.tree-findings.sk-tone-danger').first()).toBeVisible()
    await expect(tree.locator('.tree-ann').first()).toBeVisible()
    await shot(page.locator('.files-pane'), `tree-badges-${theme}.png`)

    // One page per load, which the code locator reads too: any other request revalidates it with its ETag (a 304)
    expect(pages.filter((etag) => etag === '-')).toHaveLength(2)
    expect(pages.filter((etag) => etag !== '-').every((etag) => etag.startsWith('"ann-'))).toBe(
      true,
    )
    // Hostile titles stayed text, under the strict CSP
    const hostileCard = card(page, HOSTILE_PATH)
    await reach(hostileCard)
    const hostileZone = hostileCard.locator(`[data-zone="finding:${hostile.owner.id}:0"]`)
    await expect(hostileZone).toContainText(HOSTILE_TITLE)
    await expect(hostileZone.locator('img')).toHaveCount(0)
    expect(
      await page.evaluate(
        () => (window as unknown as { __annotationXss?: boolean }).__annotationXss,
      ),
    ).toBeUndefined()
    expect(serverErrors).toEqual([])
    expect(await violations()).toEqual([])
  })
}

test('a page whose plan has not run and whose overlay is off says so, never "none"', async ({
  page,
}) => {
  const violations = await collectViolations(page)
  await page.goto('/prs/18301')
  const status = page.locator('.ann-status')
  await expect(status).toContainText('Not run at this head: Findings, Hints, Graph notes, Plan', {
    timeout: 15_000,
  })
  await expect(status).toContainText('Off: Overlay.')
  await page.locator('.ann-filter > summary').click()
  await expect(page.locator('tr[data-kind="signal"] .ann-filter-state')).toHaveText(
    'not run at this head',
  )
  await shot(page.locator('.diff-workspace'), 'batch-status.png')
  expect(await violations()).toEqual([])
})
