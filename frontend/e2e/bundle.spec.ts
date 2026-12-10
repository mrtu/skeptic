import { expect, test, type Page } from '@playwright/test'
import { collectServerErrors } from './server-errors'

// U3-2: Monaco is several megabytes. It must load with the first focused file, not with the entry bundle.
// `MonacoEnvironment` is set by src/monaco/setup.ts only, so a script that names it carries the setup.
const MARKER = 'MonacoEnvironment'
const PR = 18340
const FOCUS_PATH = 'polymon/src/test/java/io/netspring/polymon/experiments/Experiment12Service.java'

function collectScripts(page: Page) {
  const scripts = new Map<string, Promise<string>>()
  page.on('response', (response) => {
    // A body can be gone once the page moves on. Such a script is counted as empty
    if (response.url().endsWith('.js'))
      scripts.set(
        response.url(),
        response.text().catch(() => ''),
      )
  })
  return async () => {
    const entries = await Promise.all(
      [...scripts].map(async ([url, text]) => ({ url, text: await text })),
    )
    return entries
  }
}

test('the workspace loads without Monaco, and focusing a file loads it', async ({ page }) => {
  const scripts = collectScripts(page)
  const serverErrors = collectServerErrors(page)

  await page.goto(`/prs/${PR}`)
  await expect(page.locator('section.file-diff table.light-diff').first()).toBeVisible()

  const before = await scripts()
  expect(before.length).toBeGreaterThan(0)
  expect(before.filter((s) => s.text === '').map((s) => s.url)).toEqual([])
  expect(before.filter((s) => s.text.includes(MARKER)).map((s) => s.url)).toEqual([])
  const bytes = before.reduce((sum, s) => sum + s.text.length, 0)
  expect(bytes).toBeLessThan(1_500_000)

  // The marker is real: the editor's chunk carries it. A click on a changed file in the repository tree (UX-8)
  // focuses it in the editor
  await page
    .getByRole('tree', { name: 'Files' })
    .locator(`[role="treeitem"][data-path="${FOCUS_PATH}"] > .tree-row`)
    .click()
  await expect(page.locator('.monaco-diff-editor')).toBeVisible()
  const after = await scripts()
  expect(after.some((s) => s.text.includes(MARKER))).toBe(true)
  expect(serverErrors).toEqual([])
})
