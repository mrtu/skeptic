import { expect, test, type Page } from '@playwright/test'
import { collectServerErrors } from './server-errors'
import { collectViolations } from './violations'

// A security check must pass every run: no retry may hide a violation (wave UXb review, CO-7)
test.describe.configure({ retries: 0 })

// UX-7: the queue on the production build with the MSW mocks (`yarn e2e`), in both themes, under the CSP of
// contracts/csp.txt. The mocks hold a PR in every freshness state and a running review

const row = (page: Page, pr: number) => page.locator(`tr[data-pr="${pr}"]`)

for (const theme of ['light', 'dark'] as const) {
  test(`the queue in the ${theme} theme: freshness, verdicts, findings, history`, async ({
    page,
  }) => {
    const violations = await collectViolations(page)
    const serverErrors = collectServerErrors(page)
    await page.emulateMedia({ colorScheme: theme })
    await page.goto('/')
    await expect(page.locator('html')).toHaveAttribute('data-theme', theme)

    await expect(row(page, 18287)).toContainText('Current')
    await expect(row(page, 18288)).toContainText('Running')
    await expect(row(page, 18301)).toContainText('Stale')
    await expect(row(page, 18302)).toContainText('Rebased')
    await expect(row(page, 18303)).toContainText('Unknown')
    await expect(row(page, 18304)).toContainText('Not reviewed')
    await expect(row(page, 18301)).toContainText('Changes requested')
    await expect(row(page, 18301)).toContainText('B1')
    // Rows stay 32 px: the queue is scanned, not read
    const height = await row(page, 18301).evaluate((r) => r.getBoundingClientRect().height)
    expect(height).toBeLessThanOrEqual(33)

    const tabs = page.getByRole('tablist', { name: 'Filter PRs by review freshness' })
    await tabs.getByRole('tab', { name: /Stale/ }).click()
    await expect(page).toHaveURL(/\?filter=stale/)
    await expect(page.locator('tbody tr')).toHaveCount(3)
    await tabs.getByRole('tab', { name: /All/ }).click()

    await row(page, 18301).locator('.sk-link-button').click()
    const history = page.getByRole('dialog', { name: 'Review history of #18301' })
    await expect(history.getByRole('listitem')).toHaveCount(2)
    await expect(history).toContainText('Check the org scoping in the DAO first.')
    // Not clipped by the table: the whole panel is in the viewport
    const box = await history.boundingBox()
    expect(box && box.y + box.height).toBeLessThanOrEqual(page.viewportSize()!.height)
    await page.keyboard.press('Escape')
    await expect(history).toBeHidden()

    // The click on Last run picked 18301: j, k and Enter move from there
    await page.keyboard.press('j')
    await expect(row(page, 18302)).toHaveAttribute('data-selected', 'true')
    await page.keyboard.press('k')
    await page.keyboard.press('k')
    await expect(row(page, 18288)).toHaveAttribute('data-selected', 'true')
    await expect(row(page, 18288)).toBeFocused()
    await page.keyboard.press('Enter')
    await expect(page).toHaveURL(/\/prs\/18288$/)

    expect(await violations()).toEqual([])
    expect(serverErrors).toEqual([])
  })
}

test('starts a review with context and watches its trace advance on the job page', async ({
  page,
}) => {
  const violations = await collectViolations(page)
  const serverErrors = collectServerErrors(page)
  await page.goto('/')
  await row(page, 18301).getByRole('button', { name: 'More actions for #18301' }).click()
  await page.getByRole('menuitem', { name: /Review with options/ }).click()
  const dialog = page.getByRole('dialog', { name: 'Re-review #18301' })
  await expect(dialog.getByLabel('Model')).toHaveValue('opus')
  await dialog.getByLabel('Effort').selectOption('max')
  await dialog
    .getByLabel('Context for this review')
    .fill('Is the archive path <b>scoped</b> by org?')
  await expect(dialog).toContainText('41 / 2,000 characters')
  await dialog.getByRole('button', { name: 'Start re-review' }).click()
  await expect(dialog).toBeHidden()
  await expect(page.getByRole('status')).toContainText('Re-review of #18301 queued')
  await page.getByRole('link', { name: 'View job' }).click()

  await expect(page).toHaveURL(/\/jobs\/01JEX0NEW/)
  const context = page.getByRole('region', { name: 'Context for this review' })
  await expect(context).toContainText('Is the archive path <b>scoped</b> by org?')
  await expect(context.locator('b')).toHaveCount(0)
  const trace = page.getByRole('region', { name: 'Agent trace' })
  await expect(trace).toContainText('opus · max')
  const steps = trace.getByRole('list', { name: 'Steps' }).getByRole('listitem')
  const before = await steps.count()
  await expect.poll(() => steps.count(), { timeout: 15_000 }).toBeGreaterThan(before + 2)
  await expect(trace).toContainText('submit_finding', { timeout: 30_000 })
  expect(await violations()).toEqual([])
  expect(serverErrors).toEqual([])
})

// UX-12: a PR added from the queue is synced first. A review, which costs money, waits for the dialog's confirm
for (const theme of ['light', 'dark'] as const) {
  test(`adds a PR from the queue in the ${theme} theme: sync and review, sync only`, async ({
    page,
  }) => {
    const violations = await collectViolations(page)
    const serverErrors = collectServerErrors(page)
    // The service worker hides the bodies from Playwright: Vitest checks them, this counts the posts
    let posted = 0
    page.on('request', (request) => {
      if (request.method() === 'POST' && new URL(request.url()).pathname === '/api/jobs') posted++
    })
    await page.emulateMedia({ colorScheme: theme })
    await page.goto('/')
    await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
    await expect(row(page, 18304)).toBeVisible()

    const add = page.getByRole('form', { name: 'Add PR' })
    const box = add.getByRole('textbox', { name: 'PR to add: number or GitHub URL' })
    await page.keyboard.press('a')
    await expect(box).toBeFocused()
    await box.fill('not a PR')
    await add.getByRole('button', { name: /Sync only/ }).click()
    await expect(add.getByRole('alert')).toContainText('Not a PR')
    expect(posted).toBe(0)

    await box.fill('https://github.com/netspringio/netspring/pull/18304/files')
    await add.getByRole('button', { name: /Sync and review/ }).click()
    const dialog = page.getByRole('dialog', { name: 'Review #18304' })
    await expect(dialog).toBeVisible()
    // The sync only: the review waits for the confirm
    expect(posted).toBe(1)
    await dialog.getByLabel('Effort').selectOption('low')
    await dialog.getByRole('button', { name: 'Start review' }).click()
    await expect(page).toHaveURL(/\/prs\/18304$/)
    expect(posted).toBe(2)

    await page.goto('/')
    await expect(row(page, 18304)).toBeVisible()
    await page.keyboard.press('a')
    await page.keyboard.type('18303')
    await add.getByRole('button', { name: /Sync only/ }).click()
    await expect(page).toHaveURL(/\/prs\/18303$/)
    expect(posted).toBe(3)

    expect(await violations()).toEqual([])
    expect(serverErrors).toEqual([])
  })
}
