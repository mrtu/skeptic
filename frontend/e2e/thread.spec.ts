import { expect, test, type Page } from '@playwright/test'
import { collectServerErrors } from './server-errors'
import { collectViolations } from './violations'

// THR-6: a finding's thread on the production build with the MSW mocks (`yarn e2e`), under the CSP of
// contracts/csp.txt, in both themes: open a finding, send a message, see the mocked reply and its proposal, accept
// it and see it in the pending bar. The hostile thread is inert. No CSP violation, and no request to any origin but
// the app's. A security check must pass every run: no retries
test.describe.configure({ retries: 0 })

const PR = 18287

/** Screenshots for the review, when `THR6_SHOTS` names a directory. */
async function shot(page: Page, name: string) {
  const dir = process.env.THR6_SHOTS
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

const mod = process.platform === 'darwin' ? 'Meta' : 'Control'

for (const theme of ['light', 'dark'] as const) {
  test(`a finding's thread in the ${theme} theme: ask, see the reply and its proposal, accept it`, async ({
    page,
    baseURL,
  }) => {
    const violations = await collectViolations(page)
    const serverErrors = collectServerErrors(page)
    const foreign = collectForeign(page, new URL(baseURL!).origin)
    await page.emulateMedia({ colorScheme: theme })
    await page.setViewportSize({ width: 1440, height: 900 })

    await page.goto(`/prs/${PR}`)
    const pane = page.getByRole('tabpanel').first()
    const bar = page.getByRole('region', { name: 'Pending edits' })
    await expect(bar).toContainText('No pending edits')

    // The list: a thread count and a proposals dot on the thread's finding
    const row = page.locator('.finding-row', { hasText: 'Missing org scope on save' })
    const mark = row.getByRole('button', {
      name: /Open the thread: 3 messages, 1 proposal waiting/,
    })
    await expect(mark).toBeVisible()

    // Open it: the header, the thread, the proposal under the reply that made it
    await mark.click()
    const detail = page.getByRole('region', { name: 'Finding 18287-W3' })
    await expect(detail.getByRole('heading', { name: 'Missing org scope on save' })).toBeVisible()
    const messages = detail.getByRole('list', { name: 'Messages' })
    await expect(messages.locator(':scope > li')).toHaveCount(3)
    await expect(
      detail.getByRole('article', { name: 'Proposal: severity Warning → Nit' }),
    ).toBeVisible()
    await shot(page, `${theme}-1-finding-with-thread`)

    // Send: the reply runs with its figures, then lands with a text proposal
    const editor = page.locator('.cm-content[aria-label="Message to the agent"]')
    await editor.click()
    await page.keyboard.type('Do the other callers of save pass OrgFilter too?')
    await detail.getByRole('button', { name: 'Add context' }).click()
    await detail.getByLabel(/^Attached context/).fill('at OrgFilter.doFilter(OrgFilter.java:41)')
    await detail.locator('.thr-composer').evaluate((node) => node.scrollIntoView({ block: 'end' }))
    await shot(page, `${theme}-4-composer`)
    await editor.click()
    await page.keyboard.press(`${mod}+Enter`)
    const running = detail.getByRole('listitem', { name: 'The agent is replying' })
    await expect(running).toBeVisible()
    await expect(running.getByRole('link', { name: 'Live trace' })).toBeVisible()
    await running.evaluate((node) => node.scrollIntoView({ block: 'center' }))
    await shot(page, `${theme}-5-running-reply`)
    await expect(running).toHaveCount(0, { timeout: 15_000 })
    const proposal = detail.getByRole('article', {
      name: /Proposal: text: What and 1 evidence anchor/,
    })
    await expect(proposal).toBeVisible()
    await expect(proposal.locator('ins').first()).toBeVisible()
    await proposal.evaluate((node) => node.scrollIntoView({ block: 'center' }))
    await shot(page, `${theme}-2-pending-agent-proposal`)

    // Accept: it becomes a pending edit, accepted from the agent
    await proposal.getByRole('button', { name: 'Accept' }).click()
    await expect(detail.getByText(/^Accepted, pending export: text: What/)).toBeVisible()
    await expect(bar).toContainText('1 pending edit on 1 finding')
    await expect(bar).toContainText('1 accepted from the agent')

    // The hostile thread: inert, flagged, and a stale proposal that asks before it is accepted
    await page.keyboard.press('Escape')
    await expect(detail).toHaveCount(0)
    await page
      .locator('.finding-row', { hasText: 'Name the retry constant' })
      .getByRole('button', { name: /Open the thread/ })
      .click()
    const hostile = page.getByRole('region', { name: 'Finding 18287-S1' })
    const stale = hostile.getByRole('article', { name: /Proposal: text: What/ })
    await expect(stale).toContainText('finding changed since')
    // CodeMirror draws its own src-less widget buffers as img: the thread itself has none
    await expect(hostile.locator('.thr-thread').locator('img, script, iframe')).toHaveCount(0)
    await expect(hostile.locator('a[href^="javascript"]')).toHaveCount(0)
    await expect(stale.locator('[data-rule="image"]')).toContainText('https://evil.example/p.gif')
    expect(await page.evaluate(() => (window as { __thrXss?: unknown }).__thrXss)).toBe(undefined)
    await stale.evaluate((node) => node.scrollIntoView({ block: 'start' }))
    await shot(page, `${theme}-3-stale-proposal`)
    await stale.getByRole('button', { name: 'Accept…' }).click()
    const confirm = page.getByRole('dialog', { name: "Accept the agent's proposal?" })
    await expect(confirm).toContainText('The finding changed since the agent proposed this')
    await confirm.getByRole('button', { name: 'Cancel' }).click()
    await expect(pane).toBeVisible()

    expect(await violations()).toEqual([])
    expect(foreign).toEqual([])
    expect(serverErrors).toEqual([])
  })
}

test('the collector sees a violation on the thread page (negative control)', async ({ page }) => {
  const violations = await collectViolations(page)
  await page.goto(`/prs/${PR}`)
  await page
    .locator('.finding-row', { hasText: 'Missing org scope on save' })
    .getByRole('button', { name: /Open the thread/ })
    .click()
  await expect(page.getByRole('list', { name: 'Messages' })).toBeVisible()
  // A remote image the policy blocks, as hostile text would load if it were ever rendered as HTML
  await page.evaluate(() => {
    const img = document.createElement('img')
    img.src = 'https://evil.example/pixel.gif'
    document.body.append(img)
  })
  await expect.poll(async () => (await violations()).length).toBeGreaterThan(0)
  expect((await violations()).some((v) => v.startsWith('img-src'))).toBe(true)
})
