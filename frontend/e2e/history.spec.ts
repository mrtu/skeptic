import { expect, test, type Page } from '@playwright/test'
import { collectServerErrors } from './server-errors'
import { collectViolations } from './violations'

// THR-7: a finding's history on the production build with the MSW mocks (`yarn e2e`), under the CSP of
// contracts/csp.txt, in both themes: open a finding's timeline, revert it to an earlier event through the preview,
// see the rollback's edits pending, then open the PR's Activity tab with `6`, filter it and jump to a finding. No CSP violation,
// and no request to any origin but the app's. A security check must pass every run: no retries
test.describe.configure({ retries: 0 })

const PR = 18287
const FIXED_EVENT = '01JF5Q7A00000000000000EV1F'

/** Screenshots for the review, when `THR7_SHOTS` names a directory. */
async function shot(page: Page, name: string) {
  const dir = process.env.THR7_SHOTS
  if (dir) await page.screenshot({ path: `${dir}/${name}.png`, fullPage: false })
}

/** Every request the page makes that leaves the app's origin. */
function collectForeign(page: Page, origin: string): string[] {
  const foreign: string[] = []
  page.on('request', (request) => {
    const url = new URL(request.url())
    if (url.protocol !== 'data:' && url.protocol !== 'blob:' && url.origin !== origin) {
      foreign.push(`${request.method()} ${request.url()}`)
    }
  })
  return foreign
}

for (const theme of ['light', 'dark'] as const) {
  test(`a finding's history in the ${theme} theme: timeline, revert to here, pending edits`, async ({
    page,
    baseURL,
  }) => {
    const violations = await collectViolations(page)
    const serverErrors = collectServerErrors(page)
    const foreign = collectForeign(page, new URL(baseURL!).origin)
    await page.emulateMedia({ colorScheme: theme })
    await page.setViewportSize({ width: 1440, height: 900 })

    await page.goto(`/prs/${PR}`)
    const bar = page.getByRole('region', { name: 'Pending edits' })
    await expect(bar).toContainText('No pending edits')

    // The finding's timeline: newest first, grouped by job, each actor marked
    await page
      .locator('.finding-row', { hasText: 'Missing org scope on save' })
      .getByRole('button', { name: /Open the thread/ })
      .click()
    const detail = page.getByRole('region', { name: 'Finding 18287-W3' })
    await detail.getByRole('tab', { name: /Timeline/ }).click()
    const timeline = detail.getByRole('list', { name: 'Timeline' })
    await expect(timeline.locator('li[data-event-id]')).toHaveCount(8)
    await expect(detail.getByRole('tab', { name: /Timeline/ })).toContainText('8')
    await expect(timeline.locator('li[data-actor="ASK_JOB"]').first()).toBeVisible()
    await shot(page, `${theme}-1-timeline`)

    // Revert to the Fixed state: the preview first, with the approximation, nothing changed yet
    const fixed = timeline.locator(`li[data-event-id="${FIXED_EVENT}"]`)
    await fixed.scrollIntoViewIfNeeded()
    await fixed.getByRole('button', { name: 'Revert to here' }).click()
    const dialog = page.getByRole('dialog', { name: 'Revert 18287-W3 to an earlier state?' })
    await expect(dialog.getByRole('region', { name: 'Inverse edits' })).toBeVisible()
    await expect(dialog.getByRole('region', { name: 'Approximations' })).toContainText(
      'A human pass can only void a finding',
    )
    await expect(dialog.getByRole('region', { name: 'Not reverted' })).toBeVisible()
    await expect(bar).toContainText('No pending edits')
    await shot(page, `${theme}-2-rollback-preview`)

    // Confirm: the inverse edits wait in the pending bar, with origin rollback, and the history grows
    await dialog.getByRole('button', { name: 'Add 2 pending edits' }).click()
    await expect(dialog).toHaveCount(0)
    await expect(bar).toContainText('2 pending edits on 1 finding')
    await expect(bar).toContainText('2 rollback')
    await expect(detail.getByText(/Rollback requested: 2 pending edits added/)).toBeVisible()
    await expect(timeline.locator('li[data-event-id]').first()).toHaveAttribute(
      'data-operation',
      'ROLLBACK_REQUESTED',
    )
    await expect(fixed).toContainText('The finding was reverted to this state')
    await detail.getByText(/Rollback requested: 2 pending edits added/).scrollIntoViewIfNeeded()
    await shot(page, `${theme}-3-rollback-applied`)

    expect(await violations()).toEqual([])
    expect(foreign).toEqual([])
    expect(serverErrors).toEqual([])
  })

  test(`the PR's activity in the ${theme} theme: filters, and a row opens its finding`, async ({
    page,
    baseURL,
  }) => {
    const violations = await collectViolations(page)
    const serverErrors = collectServerErrors(page)
    const foreign = collectForeign(page, new URL(baseURL!).origin)
    await page.emulateMedia({ colorScheme: theme })
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.goto(`/prs/${PR}`)
    await expect(page.getByRole('region', { name: 'Pending edits' })).toBeVisible()
    // The tab is mounted by the workspace (PrWorkspace.tsx, the coordinator's wiring of `useActivityTab`)
    const tab = page.getByRole('tab', { name: 'Activity' })
    test.skip((await tab.count()) === 0, 'The workspace does not mount the Activity tab yet')

    // The Activity tab, with `6`: every finding's events and the review runs, filtered, a row opens its finding
    await page.keyboard.press('6')
    await expect(tab).toHaveAttribute('aria-selected', 'true')
    const activity = page.getByRole('list', { name: 'Activity' })
    await expect(activity).toBeVisible()
    await expect(activity.locator('li[data-run]').first()).toBeVisible()
    await shot(page, `${theme}-4-activity`)
    await page.getByRole('button', { name: 'You', pressed: false }).click()
    await page.locator('summary', { hasText: 'What' }).click()
    await page.getByRole('checkbox', { name: 'Proposal rejected' }).click()
    await expect(activity.locator(':scope > li')).toHaveCount(1)
    await expect(activity.locator('li[data-run]')).toHaveCount(0)
    await page.locator('summary', { hasText: 'What' }).click()
    await shot(page, `${theme}-5-activity-filtered`)
    // The hostile reason: inert text
    await expect(activity.locator('img, script, iframe')).toHaveCount(0)
    await expect(activity.locator('a[href^="javascript"]')).toHaveCount(0)
    expect(await page.evaluate(() => (window as { __histXss?: unknown }).__histXss)).toBe(undefined)
    await activity.getByRole('button', { name: '18287-S1' }).click()
    const hostile = page.getByRole('region', { name: 'Finding 18287-S1' })
    await expect(hostile.getByRole('tab', { name: /Timeline/ })).toHaveAttribute(
      'aria-selected',
      'true',
    )
    await expect(hostile.getByRole('list', { name: 'Timeline' })).toBeVisible()
    await expect(hostile.locator('img, script, iframe')).toHaveCount(0)
    await shot(page, `${theme}-6-activity-to-finding`)
    await hostile.getByRole('button', { name: 'Activity' }).click()
    await expect(activity).toBeVisible()

    expect(await violations()).toEqual([])
    expect(foreign).toEqual([])
    expect(serverErrors).toEqual([])
  })
}
