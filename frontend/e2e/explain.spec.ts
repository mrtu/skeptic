import { expect, test, type Page } from '@playwright/test'
import { mkdirSync } from 'node:fs'
import { join } from 'node:path'
import { HOSTILE_EXPLAIN_MARK, SAVE_SITE } from '../src/mocks/explain'
import { collectServerErrors } from './server-errors'
import { collectViolations } from './violations'

// A security check must pass every run: no retry may hide a violation (wave UXb review, CO-7)
test.describe.configure({ retries: 0 })

// UI-9: Explain on the forty-file mock PR, on the production build under the CSP of contracts/csp.txt, in both
// themes. The plan mock's stories, the annotation mock's review on them, and the explanation mock: stored out of date
// (OVERLAY_CHANGED), then asked again, run and written
const PR = 18340
/** A class only the Explain screen's chunk names: the chunk loads when Explain opens, never with the workspace. */
const MARKER = 'explain-stepper'

const SHOTS = process.env.UI9_SHOTS
const shot = async (page: Page, name: string) => {
  if (!SHOTS) return
  mkdirSync(SHOTS, { recursive: true })
  await page.screenshot({ path: join(SHOTS, name) })
}

function collectScripts(page: Page) {
  const scripts = new Map<string, Promise<string>>()
  page.on('response', (response) => {
    if (response.url().endsWith('.js'))
      scripts.set(
        response.url(),
        response.text().catch(() => ''),
      )
  })
  return async () =>
    Promise.all([...scripts].map(async ([url, text]) => ({ url, text: await text })))
}

for (const theme of ['light', 'dark'] as const) {
  test(`Explain reads the PR through its flows, ${theme} theme`, async ({ page }) => {
    test.setTimeout(60_000)
    const violations = await collectViolations(page)
    const serverErrors = collectServerErrors(page)
    const scripts = collectScripts(page)
    await page.emulateMedia({ colorScheme: theme })
    await page.setViewportSize({ width: 1680, height: 1050 })

    await page.goto(`/prs/${PR}`)
    await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
    await expect(page.locator('section.file-diff')).toHaveCount(40)
    // Opt-in: the workspace never loads Explain's chunk by itself
    expect((await scripts()).filter((s) => s.text.includes(MARKER))).toEqual([])

    // ---- Open Explain: the stories, the call tree and the map
    await page.getByRole('button', { name: 'Explain', exact: true }).click()
    await expect(page.getByRole('tab', { name: 'Explain', selected: true })).toBeVisible()
    const tree = page.getByRole('list', { name: /^Call tree of/ })
    await expect(tree).toBeVisible()
    const chunk = (await scripts()).filter((s) => s.text.includes(MARKER))
    expect(chunk).toHaveLength(1)
    console.log(`Explain chunk: ${chunk[0].text.length} bytes`)
    const stories = page.getByRole('list', { name: 'Stories' })
    await expect(stories.locator('[data-story]')).toHaveCount(3)
    await expect(page.locator('.flow-node').first()).toBeVisible()
    await page.mouse.move(0, 0)
    await shot(page, `stories-and-tree-${theme}.png`)

    // ---- Step through the story: the change at the step beside what the review says
    await page.keyboard.press('ArrowRight')
    const step = page.getByRole('region', { name: 'Step' })
    await expect(step.getByText('Step 2 of 3')).toBeVisible()
    await expect(step.getByRole('table', { name: `Change in ${SAVE_SITE.path}` })).toBeVisible()
    await expect(
      step
        .getByRole('list', { name: 'Findings, hints and notes' })
        .getByText('Missing org scope on experiment lookup'),
    ).toBeVisible()
    await expect(page).toHaveURL(/tab=explain/)
    await expect(page).toHaveURL(/story=S1/)
    // The diff went with the step
    await expect(
      page.locator(`section.file-diff[data-path="${SAVE_SITE.path}"] tr.flash`).first(),
    ).toBeAttached()
    await step.scrollIntoViewIfNeeded()
    await shot(page, `step-${theme}.png`)

    // ---- A node clicked in the tree lands in the diff, and the URL keeps it
    await tree
      .locator('li.plan-tree-row', { hasText: 'saveExperiment' })
      .locator('.plan-tree-label')
      .click()
    await expect(page).toHaveURL(/node=0/)
    await expect(page.locator('section.file-diff tr.flash').first()).toBeAttached()

    // ---- The stored explanation is out of date, and says which way
    const panel = page.getByRole('region', { name: 'Explanation' })
    const stale = panel.getByRole('note', { name: 'Out of date' })
    await expect(stale).toContainText('OVERLAY_CHANGED')
    await panel.scrollIntoViewIfNeeded()
    await shot(page, `out-of-date-${theme}.png`)

    // ---- Run it again, after confirming the cap, and read a stage note on a call
    await panel.getByRole('button', { name: 'Regenerate' }).click()
    const dialog = page.getByRole('dialog', { name: 'Regenerate the explanation?' })
    await expect(dialog).toContainText('$5.00')
    await dialog.getByRole('button', { name: /Explain, up to/ }).click()
    await expect(panel.getByRole('status')).toBeVisible()
    // Queued, running, then written: current, so nothing is out of date
    await expect(panel).toHaveAttribute('data-state', 'succeeded', { timeout: 20_000 })
    await expect(stale).toHaveCount(0)
    const guard = tree.locator('li.plan-tree-row', { hasText: 'OrgGuard.require' })
    const onCall = guard.locator('[data-on="call"]', { hasText: 'Only reached once' })
    await expect(onCall).toBeVisible()
    await expect(onCall.getByRole('link', { name: /^Citation 3:/ })).toBeVisible()
    await expect(panel.getByRole('link', { name: /^Citation 1:/ })).toBeVisible()
    await expect(page.locator('.explain-ref-dropped').first()).toBeVisible()
    // The agent's text stays text
    await page.keyboard.press('ArrowDown')
    await expect(panel).toContainText('<img src=x onerror=')
    const mark = HOSTILE_EXPLAIN_MARK.replace('window.', '')
    expect(
      await page.evaluate((name) => (window as unknown as Record<string, unknown>)[name], mark),
    ).toBeUndefined()
    await page.keyboard.press('ArrowUp')
    await page.keyboard.press('ArrowRight')
    await page.keyboard.press('ArrowRight')
    await expect(step.getByText('Step 3 of 3')).toBeVisible()
    await page.mouse.move(0, 0)
    await shot(page, `explanation-${theme}.png`)

    // ---- Escape gives the pane back
    await page.keyboard.press('Escape')
    await expect(page.getByRole('tab', { name: 'Explain' })).toHaveCount(0)

    expect(serverErrors).toEqual([])
    expect(await violations()).toEqual([])
  })
}
