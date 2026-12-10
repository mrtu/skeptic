import { expect, test, type Page } from '@playwright/test'
import { collectServerErrors } from './server-errors'

// UX-9: re-reviews on the PR page, on the production build with the MSW mocks (`yarn e2e`), under the CSP, in both
// themes. A security check must pass every run: no retry may hide a violation (wave UXa review, CO-5)
test.describe.configure({ retries: 0 })

const STALE = 18301
const REBASED = 18302

/**
 * CSP violations of every page the test opens, collected in Node, so a navigation never resets them (wave UXa
 * review, UX6-2).
 */
async function collectViolations(page: Page): Promise<string[]> {
  const violations: string[] = []
  await page.exposeFunction('__reportViolation', (line: string) => violations.push(line))
  await page.addInitScript(() => {
    document.addEventListener('securitypolicyviolation', (e) => {
      ;(window as unknown as { __reportViolation: (line: string) => void }).__reportViolation(
        `${e.violatedDirective} ${e.blockedURI}`,
      )
    })
  })
  return violations
}

for (const theme of ['light', 'dark'] as const) {
  test(`a stale PR in the ${theme} theme: what changed, a re-review with context, the agent live`, async ({
    page,
  }) => {
    const violations = await collectViolations(page)
    const serverErrors = collectServerErrors(page)
    await page.emulateMedia({ colorScheme: theme })

    await page.goto(`/prs/${STALE}`)
    const bar = page.getByRole('region', { name: 'Review freshness' })
    await expect(bar).toContainText('3 new commits since the review at c1d0a6f')

    // What changed: the previous review beside the new commits and files, each finding's anchor state
    await bar.getByRole('button', { name: 'What changed' }).click()
    await expect(page).toHaveURL(/tab=since/)
    const previous = page.getByRole('region', { name: 'Previous review' })
    await expect(previous.getByRole('listitem')).toHaveCount(5)
    await expect(previous.locator('[data-anchor="LOST"]')).toContainText('lost')
    const changed = page.getByRole('region', { name: 'What changed' })
    await expect(changed.getByRole('list', { name: 'Commits since the review' })).toContainText(
      'fix: scope by org',
    )
    // Hostile subjects and titles are text: no element, no script ran
    await expect(page.locator('.rr-since img, .rr-since script')).toHaveCount(0)
    expect(await page.evaluate(() => (window as unknown as { __rrXss?: boolean }).__rrXss)).toBe(
      undefined,
    )

    // A re-review with context, from the bar: the Agent tab follows it as the stream plays
    await bar.getByRole('button', { name: 'Re-review' }).click()
    const dialog = page.getByRole('dialog', { name: `Re-review #${STALE}` })
    await dialog
      .getByRole('textbox', { name: 'Context for this review' })
      .fill('Did the org scoping land everywhere?')
    await dialog.getByRole('button', { name: 'Start re-review' }).click()
    await expect(page).toHaveURL(/tab=agent/)
    await expect(bar).toContainText('Review running')
    await expect(page.locator('.rr-page')).toHaveAttribute('data-rerun', 'true')
    const pane = page.getByRole('tabpanel')
    await expect(pane.getByLabel('Context for this review')).toHaveText(
      'Did the org scoping land everywhere?',
    )
    const steps = pane.getByRole('list', { name: 'Steps' }).getByRole('listitem')
    await expect(steps.first()).toBeVisible()
    const before = await steps.count()
    await expect.poll(() => steps.count(), { timeout: 15_000 }).toBeGreaterThan(before + 2)

    // A rebased PR offers the carry forward, with no AI
    await page.goto(`/prs/${REBASED}`)
    await expect(bar).toContainText('Rebased onto master, same changes')
    await bar.getByRole('button', { name: 'Carry forward' }).click()
    await expect(page.getByRole('dialog', { name: `Carry forward #${REBASED}` })).toContainText(
      'Rebase only',
    )
    // The first Escape closes it (UX6-1)
    await page.keyboard.press('Escape')
    await expect(page.getByRole('dialog')).toHaveCount(0)

    expect(violations).toEqual([])
    expect(serverErrors).toEqual([])
  })
}

test('the collector sees a violation (negative control)', async ({ page }) => {
  const violations = await collectViolations(page)
  await page.goto(`/prs/${STALE}`)
  await expect(page.getByRole('region', { name: 'Review freshness' })).toBeVisible()
  await page.evaluate(() => {
    const script = document.createElement('script')
    script.textContent = 'window.__inline = true'
    document.body.append(script)
  })
  await expect.poll(() => violations.length).toBeGreaterThan(0)
})
