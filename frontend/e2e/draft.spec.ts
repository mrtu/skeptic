import { expect, test, type Page } from '@playwright/test'
import { collectServerErrors } from './server-errors'

// UX-10: the Review tab on the production build with the MSW mocks (`yarn e2e`), under the CSP of contracts/csp.txt,
// in both themes: the generated draft with hostile agent text, editing the summary with a list and a pasted link,
// the preview, the pre-post check, copy, an outdated draft and a version conflict. No CSP violation with the editor
// mounted, and no request to any origin but the app's. A security check must pass every run: no retries
test.describe.configure({ retries: 0 })

const PR = 18287
const OUTDATED = 18301
const GITHUB = 'https://github.com/netspringio/netspring'

/** Screenshots for the review, when `UX10_SHOTS` names a directory. */
async function shot(page: Page, name: string) {
  const dir = process.env.UX10_SHOTS
  if (dir) await page.screenshot({ path: `${dir}/${name}.png`, fullPage: false })
}

/** CSP violations of every page, collected in Node, so a navigation never resets them (UX6-2). */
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

/** A real paste event carrying plain text and HTML, as the browser makes it from a copy elsewhere. */
async function paste(page: Page, label: string, text: string, html?: string) {
  await page.locator(`.cm-content[aria-label="${label}"]`).evaluate(
    (node, { text, html }) => {
      const data = new DataTransfer()
      data.setData('text/plain', text)
      if (html) data.setData('text/html', html)
      node.dispatchEvent(
        new ClipboardEvent('paste', { clipboardData: data, bubbles: true, cancelable: true }),
      )
    },
    { text, html },
  )
}

const mod = process.platform === 'darwin' ? 'Meta' : 'Control'

for (const theme of ['light', 'dark'] as const) {
  test(`the Review tab in the ${theme} theme: edit, preview, check and copy, never a foreign request`, async ({
    page,
    context,
    baseURL,
  }) => {
    await context.grantPermissions(['clipboard-read', 'clipboard-write'])
    const violations = await collectViolations(page)
    const serverErrors = collectServerErrors(page)
    const foreign = collectForeign(page, new URL(baseURL!).origin)
    await page.emulateMedia({ colorScheme: theme })

    // "Prepare GitHub review" in the header opens the tab
    await page.goto(`/prs/${PR}`)
    await page.getByRole('button', { name: 'Prepare GitHub review' }).click()
    await expect(page).toHaveURL(/tab=review/)
    const pane = page.locator('.draft-pane')
    await expect(pane.getByRole('heading', { name: 'GitHub review' })).toBeVisible()
    await expect(page.locator('.cm-content[aria-label="Review summary"]')).toBeVisible()
    const hostile = pane.getByRole('listitem', { name: /ExperimentHandler\.java:102-105/ })
    await expect(hostile).toBeVisible()
    // The hostile generated comment: inert in the preview, flagged by the check
    await expect(hostile.locator('.md-preview img, .md-preview script')).toHaveCount(0)
    expect(await page.evaluate(() => (window as { __draftXss?: boolean }).__draftXss)).toBe(
      undefined,
    )
    await expect(hostile.getByText(/\d+ to check/)).toBeVisible()
    await shot(page, `${theme}-1-generated-draft`)

    // The summary: a list continued by Enter, a URL pasted over a word, the clipboard's HTML ignored
    const summary = page.locator('.cm-content[aria-label="Review summary"]')
    await summary.click()
    await page.keyboard.press(`${mod}+Home`)
    await page.keyboard.press('Enter')
    await page.keyboard.press('Enter')
    await page.keyboard.press(`${mod}+Home`)
    await page.keyboard.type('- Scope the listing by org')
    await page.keyboard.press('Enter')
    await page.keyboard.type('Add a test per org')
    await page.keyboard.press('Enter')
    await page.keyboard.press('Enter')
    await expect(summary).toContainText('- Add a test per org')
    // The second Enter ended the list: select words of the item above
    await page.keyboard.press('ArrowUp')
    await page.keyboard.press('End')
    for (let i = 0; i < 'test per org'.length; i++) await page.keyboard.press('Shift+ArrowLeft')
    await paste(
      page,
      'Review summary',
      'https://example.com/tests',
      '<img src=x onerror="window.__draftXss=1">',
    )
    await expect(summary).toContainText('- Add a [test per org](https://example.com/tests)')
    await expect(summary.locator('img')).toHaveCount(0)
    await expect(pane.getByText(/1 unsaved change/)).toBeVisible()

    // ⌘⇧P: the preview, through the sanitiser
    await page.keyboard.press(`${mod}+Shift+P`)
    const preview = pane.getByLabel('Review summary: preview')
    await expect(preview.getByRole('link', { name: /test per org/ })).toHaveAttribute(
      'href',
      'https://example.com/tests',
    )
    await expect(preview.locator('li')).toHaveCount(4)
    await shot(page, `${theme}-2-edited-summary-preview`)

    // ⌘Enter from the editor saves: back to Write first
    await page.keyboard.press(`${mod}+Shift+P`)
    await expect(summary).toBeFocused()
    await page.keyboard.press(`${mod}+Enter`)
    await expect(pane.getByText('Saved · v2')).toBeVisible()

    // Copy review: the pre-post check first, then the summary as plain text
    await pane.getByRole('button', { name: 'Copy review' }).click()
    const check = page.getByRole('dialog', {
      name: 'Check the summary and comments, then copy the summary',
    })
    await expect(check.locator('[data-rule="html-comment"]')).toHaveCount(1)
    await expect(check.locator('[data-rule="mention"]')).toContainText('@netspringio/security')
    await expect(check.locator('[data-rule="invisible"]').first()).toContainText('U+202E')
    await expect(check.locator('img, script')).toHaveCount(0)
    await shot(page, `${theme}-4-pre-post-check`)
    await check.getByRole('button', { name: 'Copy summary anyway' }).click()
    await expect(pane.getByText(/Summary copied/)).toBeVisible()
    const copied = await page.evaluate(() => navigator.clipboard.readText())
    expect(
      copied.startsWith(
        '- Scope the listing by org\n- Add a [test per org](https://example.com/tests)',
      ),
    ).toBe(true)

    // Open on GitHub is a link to the files view, never a call
    await expect(pane.getByRole('link', { name: /Open on GitHub/ })).toHaveAttribute(
      'href',
      `${GITHUB}/pull/${PR}/files`,
    )

    // A save from elsewhere meanwhile: the conflict, then the user's change reapplied
    await page.evaluate(async (pr) => {
      const draft = await (await fetch(`/api/prs/${pr}/draft`)).json()
      await fetch(`/api/prs/${pr}/draft`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json', 'X-Skeptic': '1' },
        body: JSON.stringify({ ...draft, event: 'COMMENT' }),
      })
    }, PR)
    await pane
      .getByRole('listitem', { name: /ValidationService\.java:25-30/ })
      .getByRole('checkbox', { name: 'Posted' })
      .check()
    await pane.getByRole('button', { name: 'Save', exact: true }).click()
    const conflict = pane.getByRole('region', { name: 'Draft conflict' })
    await expect(conflict).toContainText('now v3')
    await shot(page, `${theme}-5-version-conflict`)
    await conflict.getByRole('button', { name: 'Reapply my changes' }).click()
    await pane.getByRole('button', { name: 'Save', exact: true }).click()
    await expect(pane.getByText('Saved · v4')).toBeVisible()
    await expect(pane.getByRole('radio', { name: 'Comment' })).toBeChecked()

    // An outdated draft: each comment's move, the lost one flagged
    await page.goto(`/prs/${OUTDATED}?tab=review`)
    await expect(pane.getByRole('region', { name: 'Outdated draft' })).toBeVisible()
    await expect(
      pane.getByRole('listitem', { name: /ExperimentHandler\.java:102-105/ }),
    ).toContainText('→ 110-113')
    await expect(pane.locator('[data-anchor="LOST"]')).toContainText('lines gone')
    // The pane's own scroller, not the page, shows the comments
    await pane.getByRole('region', { name: 'Line comments' }).evaluate((node) => {
      const scroller = node.closest('.draft-scroll')!
      scroller.scrollTop += node.getBoundingClientRect().top - scroller.getBoundingClientRect().top
    })
    await shot(page, `${theme}-3-outdated-comments`)

    expect(violations).toEqual([])
    expect(foreign).toEqual([])
    expect(serverErrors).toEqual([])
  })
}
