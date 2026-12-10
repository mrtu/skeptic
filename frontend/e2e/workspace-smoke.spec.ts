import { expect, test, type Page } from '@playwright/test'
import { collectServerErrors } from './server-errors'
import { collectViolations } from './violations'

// A security check must pass every run: no retry may hide a violation (wave UXb review, CO-7)
test.describe.configure({ retries: 0 })

// UX-8: the PR workspace on the production build, under the CSP of contracts/csp.txt, in both themes. PR 18287 of
// src/mocks/prs.ts: two changed files in a small repository (src/mocks/tree.ts), a finding on a changed file and one
// in a file the PR does not change
const PR = 18287
const HEAD = 'a3b79471234567890abcdef1234567890abcdef1'
const HANDLER = 'polymon/handlers/ExperimentHandler.java'
const VALIDATION = 'polymon/handlers/ValidationService.java'
const UNCHANGED = 'polymon/handlers/DashboardHandler.java'
// The forty-file PR of src/mocks/diff.ts
const LONG_PR = 18340

const treeItem = (page: Page, path: string) =>
  page.getByRole('tree', { name: 'Files' }).locator(`[role="treeitem"][data-path="${path}"]`)

for (const theme of ['light', 'dark'] as const) {
  test(`the PR workspace in sync, ${theme} theme`, async ({ page }) => {
    const violations = await collectViolations(page)
    const serverErrors = collectServerErrors(page)
    const remote: string[] = []
    const listed: string[] = []
    page.on('request', (request) => {
      const url = new URL(request.url())
      if (!request.url().startsWith(`http://127.0.0.1:${process.env.E2E_PORT}/`))
        remote.push(request.url())
      if (url.pathname === `/api/code/${HEAD}/tree`) listed.push(url.searchParams.get('path') ?? '')
    })
    await page.emulateMedia({ colorScheme: theme })
    await page.setViewportSize({ width: 1440, height: 720 })

    const response = await page.goto(`/prs/${PR}`)
    expect(response?.headers()['content-security-policy']).toContain("script-src 'self'")
    await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
    await expect(page.locator('.pr-header h1')).toContainText(`PR #${PR}`)
    await expect(page.locator('.pr-header')).toContainText('Current')

    // The whole repository: the changed files' folders open, the others closed and not listed yet
    await expect(treeItem(page, VALIDATION)).toBeVisible()
    await expect(treeItem(page, 'opal')).toHaveAttribute('aria-expanded', 'false')
    expect(listed).not.toContain('opal')
    // Opened, a folder is listed then
    await treeItem(page, 'opal').locator('.tree-row').first().click()
    await expect(treeItem(page, 'opal/src')).toBeVisible()
    expect(listed).toContain('opal')

    // A click on a changed file jumps the diff to it and focuses it in the editor
    await treeItem(page, VALIDATION).click()
    await expect(page).toHaveURL(/file=polymon%2Fhandlers%2FValidationService\.java/)
    const validation = page.locator(`section.file-diff[data-path="${VALIDATION}"]`)
    await expect(validation).toHaveClass(/focused/)
    await expect(validation.locator('.monaco-diff-editor')).toBeVisible()

    // A click on a finding lands on its lines: the viewed file opens, the zone is in view, the lines flash
    const pane = page.getByRole('tabpanel')
    await pane.getByRole('button', { name: /Incomplete validation/ }).click()
    await expect(page).toHaveURL(/finding=/)
    const handler = page.locator(`section.file-diff[data-path="${HANDLER}"]`)
    const zone = handler.locator('.light-diff-zone .diff-zone-finding.selected')
    await expect(zone).toBeInViewport()
    await expect(handler.locator('tr.flash').first()).toBeAttached()
    await expect(treeItem(page, HANDLER)).toHaveAttribute('aria-selected', 'true')

    // A finding in a file this PR does not change says so, and opens it read-only
    await pane.getByRole('button', { name: /Potential SQL injection/ }).click()
    await expect(pane.getByText(/in a file this PR does not change/)).toBeVisible()
    await expect(pane.getByText('remote image blocked', { exact: false })).toBeVisible()

    // A file the PR does not change opens read-only in the centre, with a way back
    await treeItem(page, UNCHANGED).click()
    const bar = page.locator('.unchanged-bar')
    await expect(bar).toContainText('Not changed in this PR')
    await expect(page.locator('.unchanged-file .monaco-editor')).toBeVisible()
    await bar.getByRole('button', { name: 'Back to diff' }).click()
    await expect(bar).toHaveCount(0)
    await expect(validation).toBeVisible()

    // Scrolling the diff selects the topmost file in the tree: the forty-file PR, which is long enough to scroll
    await page.goto(`/prs/${LONG_PR}`)
    await expect(page.locator('section.file-diff')).toHaveCount(40)
    const diff = page.locator('.diff-workspace')
    // Files mount and unmount as the diff scrolls, so heights settle a moment later: the top file and the tree's
    // selection are read together until they agree
    const topAndSelected = () =>
      page.evaluate(() => {
        const el = document.querySelector<HTMLElement>('.diff-workspace')!
        const edge = el.getBoundingClientRect().top + 48
        const cards = [...el.querySelectorAll<HTMLElement>('section.file-diff')]
        const top = cards.find((card) => card.getBoundingClientRect().bottom > edge)?.dataset.path
        const selected = document.querySelector<HTMLElement>(
          '[role="tree"] [role="treeitem"][aria-selected="true"]',
        )?.dataset.path
        return { top, same: top !== undefined && top === selected }
      })
    let first: string | undefined
    for (const by of [6000, 9000]) {
      await diff.evaluate((el, px) => (el.scrollTop += px), by)
      await expect.poll(async () => (await topAndSelected()).same, { timeout: 10_000 }).toBe(true)
      const { top } = await topAndSelected()
      expect(top).not.toBe(first)
      first = top
    }
    // The selected file is in the tree's view
    await expect(
      page.getByRole('tree', { name: 'Files' }).locator('[aria-selected="true"] > .tree-row'),
    ).toBeInViewport()

    // On a fresh page, a jump to a far file lands on it, once the placeholders above it have grown into files (U8-1)
    const far = await page.locator('section.file-diff').nth(36).getAttribute('data-path')
    await page.goto(`/prs/${LONG_PR}?file=${encodeURIComponent(far!)}`)
    await expect(page.locator('section.file-diff')).toHaveCount(40)
    await expect.poll(async () => (await topAndSelected()).top, { timeout: 10_000 }).toBe(far)
    // And from the tree, on a fresh page
    const further = await page.locator('section.file-diff').nth(37).getAttribute('data-path')
    await page.goto(`/prs/${LONG_PR}`)
    await expect(page.locator('section.file-diff')).toHaveCount(40)
    await treeItem(page, further!).locator('.tree-row').first().click()
    await expect.poll(async () => (await topAndSelected()).top, { timeout: 10_000 }).toBe(further)

    expect(remote).toEqual([])
    expect(serverErrors).toEqual([])
    expect(await violations()).toEqual([])
  })
}
