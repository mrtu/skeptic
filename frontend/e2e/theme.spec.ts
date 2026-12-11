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

/**
 * CSP violations of every page the test opens, collected in Node: a navigation never resets them (wave UXa review,
 * UX6-2). The negative control at the end shows a violation on an earlier page is still counted.
 */
async function collectViolations(page: Page): Promise<() => Promise<string[]>> {
  const violations: string[] = []
  await page.exposeFunction('__reportViolation', (line: string) => violations.push(line))
  await page.addInitScript(() => {
    document.addEventListener('securitypolicyviolation', (e) => {
      ;(window as unknown as { __reportViolation: (line: string) => void }).__reportViolation(
        `${e.violatedDirective} ${e.blockedURI}`,
      )
    })
  })
  return async () => [...violations]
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

  // The Review tab with its CodeMirror editor mounted (UX-10)
  await page.goto('/prs/18287?tab=review')
  await expect(page.locator('.cm-content[aria-label="Review summary"]')).toBeVisible()
  await expect(page.locator('.draft-pane .md-field').first()).toHaveCSS(
    'background-color',
    BACKGROUND[theme],
  )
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

test('the collector keeps a violation from an earlier page (negative control, UX6-2)', async ({
  page,
}) => {
  const violations = await collectViolations(page)
  await page.goto('/')
  await expect(page.getByRole('banner')).toBeVisible()
  // An inline script the policy blocks, on the first page only
  await page.evaluate(() => {
    const script = document.createElement('script')
    script.textContent = 'window.__inline = 1'
    document.head.append(script)
  })
  await expect.poll(async () => (await violations()).length).toBeGreaterThan(0)
  await page.goto('/jobs')
  await expect(page.getByRole('heading', { name: 'Jobs' })).toBeVisible()
  expect((await violations()).some((v) => v.startsWith('script-src'))).toBe(true)
  expect(await page.evaluate(() => (window as { __inline?: number }).__inline)).toBe(undefined)
})

/**
 * What the page looked like at its first rendering opportunity: `requestAnimationFrame` runs just before the browser
 * paints a frame, and never while a render-blocking resource is pending, so its first callback sees the first paint.
 */
interface FirstFrame {
  theme: string | undefined
  background: string
}

/**
 * Opens `/` with `stored` saved as the user's choice (nothing saved for System) and the system set to `system`, with
 * the entry module held back so the browser has every chance to paint before it runs (wave UXa review, UX6-8).
 */
async function firstFrame(
  page: Page,
  stored: Theme | 'system',
  system: Theme,
): Promise<FirstFrame> {
  await page.emulateMedia({ colorScheme: system })
  await page.addInitScript((choice) => {
    if (choice === 'system') window.localStorage.removeItem('skeptic.theme')
    else window.localStorage.setItem('skeptic.theme', choice)
    requestAnimationFrame(() => {
      const body = document.body ?? document.documentElement
      ;(window as unknown as { __firstFrame: FirstFrame }).__firstFrame = {
        theme: document.documentElement.dataset.theme,
        background: getComputedStyle(body).backgroundColor,
      }
    })
  }, stored)
  // The entry module is large: hold it back, so a frame surely comes first unless something blocks rendering
  await page.route(/\/assets\/index-[^/]*\.js$/, async (route) => {
    await new Promise((resolve) => setTimeout(resolve, 750))
    await route.continue()
  })
  await page.goto('/')
  await expect(page.getByRole('banner')).toBeVisible()
  return page.evaluate(() => (window as unknown as { __firstFrame: FirstFrame }).__firstFrame)
}

for (const stored of ['light', 'dark'] as const) {
  const system: Theme = stored === 'light' ? 'dark' : 'light'

  test(`the first paint is already in the stored ${stored} theme, against the system (UX6-8)`, async ({
    page,
  }) => {
    const violations = await collectViolations(page)
    expect(await firstFrame(page, stored, system)).toEqual({
      theme: stored,
      background: BACKGROUND[stored],
    })
    // The app takes over in the same theme
    await expectTheme(page, stored)
    expect(await violations()).toEqual([])
  })

  test(`with no stored choice the first paint follows the ${stored} system setting`, async ({
    page,
  }) => {
    const violations = await collectViolations(page)
    expect(await firstFrame(page, 'system', stored)).toEqual({
      theme: stored,
      background: BACKGROUND[stored],
    })
    await expectTheme(page, stored)
    expect(await violations()).toEqual([])
  })
}

test('the theme boot script is a classic script in the head, before the stylesheet', async ({
  page,
}) => {
  const response = await page.request.get('/theme-boot.js')
  expect(response.status()).toBe(200)
  expect(response.headers()['content-type']).toMatch(/javascript/)
  await page.goto('/')
  const head = await page.evaluate(() =>
    [...document.head.querySelectorAll('script, link[rel="stylesheet"]')].map((el) =>
      el instanceof HTMLScriptElement
        ? `${el.type || 'classic'} ${new URL(el.src).pathname}${el.async || el.defer ? ' deferred' : ''}`
        : 'stylesheet',
    ),
  )
  expect(head[0]).toBe('classic /theme-boot.js')
  expect(head).toContain('stylesheet')
})
