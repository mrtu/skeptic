import { test, expect, type Page } from '@playwright/test'
import { collectServerErrors } from './server-errors'

// A security check must pass every run: no retry may hide a violation that happens one run in three (UXa CO-5)
test.describe.configure({ retries: 0 })

// Violations are collected from the DOM's own securitypolicyviolation event. Playwright has no such page event.
async function collectViolations(page: Page) {
  await page.addInitScript(() => {
    const w = window as unknown as { __violations: string[] }
    w.__violations = []
    document.addEventListener('securitypolicyviolation', (e) => {
      w.__violations.push(`${e.violatedDirective} ${e.blockedURI}`)
    })
  })
  return () => page.evaluate(() => (window as unknown as { __violations: string[] }).__violations)
}

test.describe('CSP enforcement', () => {
  // A mock that throws answers 500 while the page may still look right: every test expects none
  let serverErrors: string[] = []
  test.beforeEach(({ page }) => {
    serverErrors = collectServerErrors(page)
  })
  test.afterEach(() => {
    expect(serverErrors).toEqual([])
  })

  test('loads with zero CSP violations', async ({ page }) => {
    const violations = await collectViolations(page)
    const response = await page.goto('/prs/18287')
    expect(response?.headers()['content-security-policy']).toContain("script-src 'self'")

    await expect(page.locator('.pr-header h1')).toContainText('PR #18287')
    // Open the hostile finding too, so its rendered body is covered
    await page.click('text=Potential SQL injection')
    await page.waitForSelector('.finding-panel')

    expect(await violations()).toEqual([])
  })

  test('the policy is enforced: an injected inline script is refused', async ({ page }) => {
    // Negative control. Without it, the zero-violation test would also pass with no CSP at all
    const violations = await collectViolations(page)
    await page.goto('/prs/18287')
    await expect(page.locator('.pr-header h1')).toContainText('PR #18287')

    await page.evaluate(() => {
      const script = document.createElement('script')
      script.textContent = 'window.__inlineRan = true'
      document.body.appendChild(script)
    })

    await expect.poll(violations).toContainEqual(expect.stringContaining('script-src'))
    expect(
      await page.evaluate(() => (window as unknown as { __inlineRan?: boolean }).__inlineRan),
    ).toBeUndefined()
  })

  test('blocks remote images in review content', async ({ page }) => {
    const remoteRequests: string[] = []

    // Track all requests
    page.on('request', (request) => {
      const url = request.url()
      // Track requests to external domains
      if (url.startsWith('https://evil.com') || url.includes('tracking.gif')) {
        remoteRequests.push(url)
      }
    })

    await page.goto('/prs/18287')

    // Wait for the page to load
    await page.waitForSelector('.pr-header h1')

    // Click on the finding that contains a remote image in its body
    await page.click('text=Potential SQL injection')

    // Wait for the finding panel to appear
    await page.waitForSelector('.finding-panel')

    // The body of this finding contains: ![remote](https://evil.com/tracking.gif)
    // It should be blocked and shown as a link instead

    // Check that the image was not loaded
    expect(remoteRequests).toHaveLength(0)

    // Check that the blocked image message is shown
    await expect(page.locator('text=remote image blocked')).toBeVisible()
  })
})
