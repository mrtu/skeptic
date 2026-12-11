import { expect, test, type Page } from '@playwright/test'
import { mkdirSync } from 'node:fs'
import { join } from 'node:path'
import { ANNOTATION_MOCK_ITEMS } from '../src/mocks/annotations'
import { collectServerErrors } from './server-errors'
import { collectViolations } from './violations'

// A security check must pass every run: no retry may hide a violation (wave UXb review, CO-7)
test.describe.configure({ retries: 0 })

// REF-2: every rendered code reference is a link that opens the same way, on the production build under the CSP of
// contracts/csp.txt, in both themes. PR 18287 of src/mocks/prs.ts has a finding whose flow steps are in a changed file
// (18287-W1) and one whose steps are in a file the PR does not change (18287-B1). The forty-file PR 18340 has the
// plan's call trees (symbol-only refs) and the annotation page's moved refs
const PR = 18287
const HEAD = 'a3b79471234567890abcdef1234567890abcdef1'
const HANDLER = 'polymon/handlers/ExperimentHandler.java'
const QUERY_BUILDER = 'polymon/db/QueryBuilder.java'
const LONG_PR = 18340
/** Where the mock index declares `ExperimentService#save`: lines 1 to 12 of the forty-file PR's first file. */
const SAVE_FILE = 'polymon/src/main/java/io/netspring/polymon/experiments/Experiment00Service.java'

const SHOTS = process.env.REF2_SHOTS
const shot = async (page: Page, name: string) => {
  if (!SHOTS) return
  mkdirSync(SHOTS, { recursive: true })
  await page.screenshot({ path: join(SHOTS, name) })
}

async function openFinding(page: Page, title: RegExp) {
  const pane = page.getByRole('tabpanel')
  await pane.getByRole('button', { name: title }).click()
  return pane
}

for (const theme of ['light', 'dark'] as const) {
  test(`code references open the same way, ${theme} theme`, async ({ page, context }) => {
    const violations = await collectViolations(page)
    const serverErrors = collectServerErrors(page)
    await page.emulateMedia({ colorScheme: theme })
    await page.setViewportSize({ width: 1440, height: 800 })

    // A flow step in a changed file: a real link, and a click lands on its lines in the diff
    await page.goto(`/prs/${PR}`)
    await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
    let pane = await openFinding(page, /Incomplete validation/)
    const step = pane.getByRole('link', { name: `Flow step 2: ${HANDLER}:102` })
    await expect(step).toBeVisible()
    const href = await step.getAttribute('href')
    expect(href).toMatch(new RegExp(`^/prs/${PR}\\?ref=skeptic:${HEAD}:h:`))
    // Keyboard: Tab reaches it with a visible focus ring
    await pane.getByRole('link', { name: `Flow step 1: ${HANDLER}:100` }).focus()
    await page.keyboard.press('Tab')
    await expect(step).toBeFocused()
    expect(await step.evaluate((el) => getComputedStyle(el).outlineStyle)).not.toBe('none')
    // The tooltip of the focused step, once the previous one has gone
    await page.waitForTimeout(600)
    await shot(page, `flow-steps-${theme}.png`)
    await page.keyboard.press('Enter')
    const handler = page.locator(`section.file-diff[data-path="${HANDLER}"]`)
    const flashed = handler.locator('tr.flash')
    await expect(flashed.first()).toBeAttached()
    await expect(flashed.first()).toContainText('102')
    await expect(page.locator('.unchanged-file')).toHaveCount(0)

    // A flow step in a file the PR does not change opens it in the centre pane, at its line
    pane = await openFinding(page, /Potential SQL injection/)
    await pane.getByRole('link', { name: `Flow step 2: ${QUERY_BUILDER}:47` }).click()
    await expect(page).toHaveURL(/file=polymon%2Fdb%2FQueryBuilder\.java&line=47|line=47.*file=/)
    await expect(page.locator('.unchanged-bar')).toContainText('Not changed in this PR')
    await expect(page.locator('.unchanged-file .monaco-editor')).toBeVisible()
    const notice = page.locator('.ref-notice')
    await expect(notice.getByRole('link', { name: 'Open in code screen' })).toHaveAttribute(
      'href',
      new RegExp(`^/code/${HEAD}/polymon/db/QueryBuilder\\.java\\?base=[0-9a-f]{40}#L47$`),
    )

    // A copied link reopens the same place, in a new tab
    const copied = await context.newPage()
    await copied.emulateMedia({ colorScheme: theme })
    await copied.goto(href!)
    const again = copied.locator(`section.file-diff[data-path="${HANDLER}"] tr.flash`)
    await expect(again.first()).toBeAttached()
    await expect(again.first()).toContainText('102')
    await copied.close()

    // A symbol-only ref (a story node of the plan) opens its declaration through /api/code/{sha}/symbol
    await page.goto(`/prs/${LONG_PR}`)
    await expect(page.locator('section.file-diff')).toHaveCount(40)
    const plan = page.getByRole('region', { name: 'Plan' })
    await plan.getByRole('button', { name: 'Stories' }).click()
    const s1 = plan.locator('[data-story="S1"]')
    if ((await s1.locator('.plan-tree').count()) === 0) await s1.getByRole('button').first().click()
    const node = s1.locator('a.plan-tree-node', { hasText: 'ExperimentService.save' })
    await expect(node).toHaveAttribute('href', /\?ref=skeptic:[0-9a-f]{40}:h::S/)
    // Hovering looks its declaration up, and the tooltip names it
    const asked = page.waitForRequest((r) => new URL(r.url()).pathname.endsWith('/symbol'))
    await node.hover()
    await asked
    await expect(page.locator('.sk-tooltip')).toContainText(`${SAVE_FILE}:1-12`)
    await page.waitForTimeout(400)
    await shot(page, `symbol-only-${theme}.png`)
    await node.click()
    // Its declaration is lines 1 to 12 of the first changed file, above its first hunk: the code screen opens there
    await expect(page).toHaveURL(
      new RegExp(`/code/[0-9a-f]{40}/${SAVE_FILE}\\?base=[0-9a-f]{40}#L1$`),
    )
    await expect(page.locator('.code-path')).toHaveText(SAVE_FILE)

    // A ref made at an older head lands on its re-mapped lines and says it moved (Q3)
    const moved = ANNOTATION_MOCK_ITEMS.flatMap((a) => a.targets).find(
      (t) => t.resolved.state === 'MOVED' && t.ref.path && !t.ref.symbol,
    )!
    await page.goto(`/prs/${LONG_PR}?ref=${moved.ref.text.replaceAll('%', '%25')}`)
    const movedNotice = page.locator('.ref-notice[data-state="moved"]')
    await expect(movedNotice).toContainText('moved')
    await expect(movedNotice).toContainText(/Moved from :\d+ at c0ffee0/)
    const at = page.locator(`section.file-diff[data-path="${moved.resolved.at!.path}"] tr.flash`)
    await expect(at.first()).toBeAttached()
    await shot(page, `moved-${theme}.png`)

    expect(serverErrors).toEqual([])
    expect(await violations()).toEqual([])
  })
}
