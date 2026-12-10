import { expect, test, type Page } from '@playwright/test'
import { collectServerErrors } from './server-errors'

// A security check must pass every run: no retry may hide a violation that happens one run in three (UXa CO-5)
test.describe.configure({ retries: 0 })

// UX-6: the production build in both themes, under the CSP of contracts/csp.txt (served by e2e/server.mjs). Each
// theme is reached twice: through the system setting (System, the default) and through the header's switch with the
// system set the other way
const SHA = 'c0de000000000000000000000000000000000001'
const RESOLVER =
  'polymon/src/main/java/io/netspring/polymon/handlers/graphql/ExperimentResolver.java'
const JOB = '01JDJOB1234567890ABCDEFG'

type Theme = 'light' | 'dark'

/** `--sk-bg` of each theme, as computed styles give it. */
const BACKGROUND: Record<Theme, string> = {
  light: 'rgb(255, 255, 255)',
  dark: 'rgb(13, 17, 23)',
}

/** `--sk-bg-subtle` of each theme. */
const SUBTLE: Record<Theme, string> = {
  light: 'rgb(246, 248, 250)',
  dark: 'rgb(21, 27, 35)',
}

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

async function expectTheme(page: Page, theme: Theme) {
  await expect(page.locator('html')).toHaveAttribute('data-theme', theme)
  await expect
    .poll(() => page.evaluate(() => getComputedStyle(document.body).backgroundColor))
    .toBe(BACKGROUND[theme])
  // The header follows too: it sits on --sk-bg-subtle. The theme is set before React renders, so wait for it
  const header = page.locator('.sk-header')
  await expect(header).toBeVisible()
  await expect(header).toHaveCSS('background-color', SUBTLE[theme])
}

/** The background Monaco paints its editor with. */
async function expectMonaco(page: Page, theme: Theme) {
  const editor = page.locator('.code-editor .monaco-editor').first()
  await expect(editor).toBeVisible()
  await expect
    .poll(() =>
      editor.evaluate(
        (node) =>
          getComputedStyle(node.querySelector('.monaco-editor-background') ?? node).backgroundColor,
      ),
    )
    .toBe(BACKGROUND[theme])
}

async function chooseTheme(page: Page, theme: Theme) {
  await page.getByRole('button', { name: /^Theme: / }).click()
  await page.getByRole('menuitemradio', { name: theme === 'dark' ? 'Dark' : 'Light' }).click()
}

async function visitEverything(page: Page, theme: Theme) {
  await page.goto('/')
  await expect(page.getByRole('banner')).toBeVisible()
  await expectTheme(page, theme)

  await page.goto('/jobs')
  await expect(page.getByRole('heading', { name: 'Jobs' })).toBeVisible()
  await expectTheme(page, theme)

  await page.goto(`/jobs/${JOB}`)
  await expect(page.locator('main')).toContainText(JOB.slice(0, 8))
  await expectTheme(page, theme)

  await page.goto('/prs/18287')
  await expect(page.locator('.pr-header h1')).toContainText('PR #18287')
  await page.click('text=Potential SQL injection')
  await page.waitForSelector('.finding-panel')
  await expectTheme(page, theme)

  await page.goto(`/code/${SHA}/${RESOLVER}#L14`)
  await expect(page.locator('.code-path')).toHaveText(RESOLVER)
  await expectTheme(page, theme)
  await expectMonaco(page, theme)
}

for (const theme of ['light', 'dark'] as const) {
  const other: Theme = theme === 'light' ? 'dark' : 'light'

  test.describe(`${theme} theme`, () => {
    test('through the system setting: every screen, zero CSP violations', async ({ page }) => {
      const violations = await collectViolations(page)
      const serverErrors = collectServerErrors(page)
      await page.emulateMedia({ colorScheme: theme })
      await visitEverything(page, theme)
      expect(await violations()).toEqual([])
      expect(serverErrors).toEqual([])
    })

    test('through the switch, against the system: every screen, zero CSP violations', async ({
      page,
    }) => {
      const violations = await collectViolations(page)
      const serverErrors = collectServerErrors(page)
      await page.emulateMedia({ colorScheme: other })
      await page.goto('/')
      await expectTheme(page, other)
      await chooseTheme(page, theme)
      await expectTheme(page, theme)
      // Remembered per browser: every later page load starts in it
      await visitEverything(page, theme)
      expect(await violations()).toEqual([])
      expect(serverErrors).toEqual([])
    })
  })
}

test('Monaco switches with the app while the editor is open', async ({ page }) => {
  const violations = await collectViolations(page)
  await page.emulateMedia({ colorScheme: 'light' })
  await page.goto(`/code/${SHA}/${RESOLVER}#L14`)
  await expectMonaco(page, 'light')
  await page.keyboard.press('Escape')
  await page.locator('.code-path').click()
  // ⇧D cycles System, Light, Dark: from System (light here) two presses reach Dark
  await page.keyboard.press('Shift+D')
  await page.keyboard.press('Shift+D')
  await expectTheme(page, 'dark')
  await expectMonaco(page, 'dark')
  expect(await violations()).toEqual([])
})
