import { expect, test, type Page } from '@playwright/test'
import { collectServerErrors } from './server-errors'

// The five-file repository from src/mocks/code.ts, served by MSW in the production build (`yarn e2e`)
const SHA = 'c0de000000000000000000000000000000000001'
const UNINDEXED = 'c0de000000000000000000000000000000000002'
const SERVICE = 'polymon/src/main/java/io/netspring/polymon/experiments/ExperimentService.java'
const RESOLVER =
  'polymon/src/main/java/io/netspring/polymon/handlers/graphql/ExperimentResolver.java'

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

/** The rendered line of the editor that holds `text`. */
const editorLine = (page: Page, text: string) =>
  page.locator('.code-editor .view-line', { hasText: text })

/**
 * Clicks the middle of a word on a rendered line. Monaco merges tokens of one colour into one span, so the word
 * is found by its offset in the line's text, in the editor's monospace character width.
 */
async function clickWord(
  page: Page,
  text: string,
  word: string,
  button: 'left' | 'right' = 'left',
) {
  const line = editorLine(page, text)
  const span = line.locator(':scope > span')
  // The editor may still be scrolling to the line: wait until it has settled with a box
  await expect(span).toBeVisible()
  let box: Awaited<ReturnType<typeof span.boundingBox>> = null
  await expect
    .poll(async () => {
      const before = box
      box = await span.boundingBox()
      return box !== null && before !== null && box.x === before.x && box.y === before.y
    })
    .toBe(true)
  const content = (await line.textContent()) ?? ''
  if (!box || content.length === 0) throw new Error(`No line with ${text}`)
  const at = content.indexOf(word)
  if (at < 0) throw new Error(`No ${word} in ${content}`)
  const width = box.width / content.length
  await page.mouse.click(box.x + (at + word.length / 2) * width, box.y + box.height / 2, { button })
}

test('open a file, go to definition, find callers and go back on the trail', async ({ page }) => {
  const violations = await collectViolations(page)
  const serverErrors = collectServerErrors(page)
  const remote: string[] = []
  page.on('request', (request) => {
    if (!request.url().startsWith(`http://127.0.0.1:${process.env.E2E_PORT}/`))
      remote.push(request.url())
  })

  // Open a file at a line
  const response = await page.goto(`/code/${SHA}/${RESOLVER}#L14`)
  expect(response?.headers()['content-security-policy']).toContain("script-src 'self'")
  await expect(page.locator('.code-path')).toHaveText(RESOLVER)
  await expect(page.locator('.code-editor .monaco-editor')).toBeVisible()
  const call = editorLine(page, 'service.findById(orgId, id)')
  await expect(call).toBeVisible()

  // Go to definition (F12) on the call: the declaration opens in its own file
  await clickWord(page, 'service.findById(orgId, id)', 'findById')
  await page.keyboard.press('F12')
  await expect(page.locator('.code-path')).toHaveText(SERVICE)
  await expect(page).toHaveURL(new RegExp(`/code/${SHA}/${SERVICE}#L15C`))
  const declaration = editorLine(page, 'public Experiment findById(long orgId, long id)')
  await expect(declaration).toBeVisible()

  // Find callers from the context menu: the panel lists them. The index records main methods only, as the app's
  // does until IDX-2, so the resolver is no GraphQL entry point (N21-3)
  await clickWord(page, 'public Experiment findById(long orgId, long id)', 'findById', 'right')
  await page.getByRole('menuitem', { name: /Find callers/ }).click()
  const panel = page.getByRole('complementary', { name: 'Symbol' })
  await expect(panel.locator('.code-symbol-name')).toHaveText(
    'ExperimentService.findById(long, long)',
  )
  const callers = panel.locator('.code-panel-callers')
  await expect(callers.locator('.code-site')).toHaveCount(2)
  await expect(callers).toContainText('ExperimentResolver.experiment(long, long)')
  await expect(callers).not.toContainText('GraphQL query experiment')
  await expect(callers).toContainText('ExperimentServiceTest.findsById()')

  // Hostile Javadoc stays text
  await expect(panel.locator('.code-javadoc')).toContainText('<img src=x onerror=')
  expect(
    await page.evaluate(() => (window as unknown as { __codeXss?: boolean }).__codeXss),
  ).toBeUndefined()

  // Back on the trail returns to the call
  const trail = page.getByRole('navigation', { name: 'Trail' })
  await expect(trail.locator('li')).toHaveCount(2)
  await trail.getByRole('button', { name: 'Back' }).click()
  await expect(page.locator('.code-path')).toHaveText(RESOLVER)
  await expect(page).toHaveURL(new RegExp(`/code/${SHA}/${RESOLVER}#L14$`))
  await expect(editorLine(page, 'service.findById(orgId, id)')).toBeVisible()
  await expect(trail.getByRole('button', { name: 'Forward' })).toBeEnabled()

  expect(remote).toEqual([])
  expect(serverErrors).toEqual([])
  expect(await violations()).toEqual([])
})

test('a commit that is not indexed says so plainly', async ({ page }) => {
  const violations = await collectViolations(page)
  const serverErrors = collectServerErrors(page)
  await page.goto(`/code/${UNINDEXED}/${SERVICE}#L16`)
  await expect(page.locator('.code-editor .monaco-editor')).toBeVisible()
  await expect(page.locator('.code-main')).toContainText('is not indexed')
  await expect(editorLine(page, 'dao.load(orgId, id)')).toBeVisible()
  await clickWord(page, 'dao.load(orgId, id)', 'load')
  const panel = page.getByRole('complementary', { name: 'Symbol' })
  await expect(panel).toContainText('is not indexed, so code navigation has nothing to show here')
  // F12 says why there is no definition, not Monaco's "No definition found" (UI4-2)
  await page.keyboard.press('F12')
  await expect(page.locator('.monaco-editor-overlaymessage')).toContainText('is not indexed')
  await expect(page.locator('.monaco-editor-overlaymessage')).not.toContainText(
    'No definition found',
  )
  expect(serverErrors).toEqual([])
  expect(await violations()).toEqual([])
})

test("the menu has the editor's own definition entries with their keys, not Monaco's (N21-1)", async ({
  page,
}) => {
  const serverErrors = collectServerErrors(page)
  await page.goto(`/code/${UNINDEXED}/${SERVICE}#L16`)
  await expect(editorLine(page, 'dao.load(orgId, id)')).toBeVisible()
  await clickWord(page, 'dao.load(orgId, id)', 'load', 'right')
  const goTo = page.getByRole('menuitem', { name: /^Go to definition/ })
  await expect(goTo).toBeVisible()
  const labels = (await page.getByRole('menuitem').allTextContents()).map((t) => t.trim())
  // Monaco's own entries are gone: its Go to Definition said "No definition found" with the key of overrides
  for (const monacos of [
    /^Go to Definition/,
    /^Peek$/,
    /^Go to References/,
    /^Go to Implementations/,
  ]) {
    expect(labels.filter((label) => monacos.test(label))).toEqual([])
  }
  const key = (name: RegExp) =>
    page.getByRole('menuitem', { name }).locator('.keybinding').textContent()
  expect(await key(/^Go to definition/)).toMatch(/^F12$/)
  expect(await key(/^Peek definition/)).toMatch(/^(⌥|Alt\+)F12$/)
  expect(await key(/^Implementations and overrides/)).toMatch(/^(⌘|Ctrl\+)F12$/)
  expect(await key(/^Find callers/)).toMatch(/^(⇧|Shift\+)F12$/)
  // The entry says why there is no definition. Monaco's menu takes clicks 100 ms after it opens
  await page.waitForTimeout(150)
  await goTo.click()
  await expect(page.locator('.monaco-editor-overlaymessage')).toContainText('is not indexed')
  await expect(page.locator('.monaco-editor-overlaymessage')).not.toContainText(
    'No definition found',
  )
  expect(serverErrors).toEqual([])
})

test('the file at the head offers compare with base from the PR page (UI4-5)', async ({ page }) => {
  const serverErrors = collectServerErrors(page)
  const pr = 18340
  const head = 'c0ffee0000000000000000000000000000018340'
  const path = 'polymon/src/main/java/io/netspring/polymon/experiments/Experiment00Service.java'
  await page.goto(`/prs/${pr}`)
  const card = page.getByRole('region', { name: path })
  await card.getByRole('link', { name: 'View the file' }).click()
  await expect(page).toHaveURL(new RegExp(`/code/${head}/${path}\\?base=`))
  await expect(page.locator('.code-path')).toHaveText(path)
  // Through the router, not a page load: the trail keeps the PR page, and Back returns to it (N21-8)
  const trail = page.getByRole('navigation', { name: 'Trail' })
  await expect(trail.locator('li').first()).toContainText(`PR #${pr}`)
  await page.getByRole('button', { name: /^Compare with base/ }).click()
  await expect(page.locator('.code-compare')).toContainText('on the left')
  await expect(page.locator('.code-compare .monaco-diff-editor')).toBeVisible()
  await trail.getByRole('button', { name: 'Back' }).click()
  await expect(page).toHaveURL(new RegExp(`/prs/${pr}$`))
  expect(serverErrors).toEqual([])
})
