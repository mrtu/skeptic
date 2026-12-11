import { expect, test, type Page } from '@playwright/test'
import { collectServerErrors } from './server-errors'

// Three budgets, each over scripts named by a marker in their text, never by their size:
//
// 1. The PR workspace: what the page loads before a file is focused, under 1,500,000 bytes, without Monaco (U3-2:
//    it loads with the first focused file). Two kinds of script are left out of this sum: the mock build's MSW and
//    `src/mocks` chunk, which the installed app never loads, and the plan's chunks, which have their own budget.
// 2. The plan (UI-8): the Plan panel's lazy chunk and its model chunk, loaded once the `impact` flag is on and the
//    panel renders, under 40,000 bytes together.
// 3. The entry bundle: what `/` loads carries no plan code. The plan chunks load with the PR workspace only.

// `MonacoEnvironment` is set by src/monaco/setup.ts only, so a script that names it carries the setup
const MARKER = 'MonacoEnvironment'
// MSW's worker script name: only `msw/browser`, in the mock build's `src/mocks/browser.ts` chunk, names it
const MOCK_MARKER = 'mockServiceWorker'
// `plan-unit-toggle` is a class only the Plan panel's chunk names. The coverage words are features/plan/model.ts's
const PLAN_MARKERS = ['plan-unit-toggle', 'not recorded by the index']
const PLAN_BUDGET = 40_000
const WORKSPACE_BUDGET = 1_500_000
const PR = 18340
const FOCUS_PATH = 'polymon/src/test/java/io/netspring/polymon/experiments/Experiment12Service.java'

interface Script {
  url: string
  text: string
}

const isMock = (s: Script) => s.text.includes(MOCK_MARKER)
const isPlan = (s: Script) => !isMock(s) && PLAN_MARKERS.some((m) => s.text.includes(m))
const size = (list: readonly Script[]) => list.reduce((sum, s) => sum + s.text.length, 0)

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
  return async (): Promise<Script[]> => {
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
  // The mock marker is real: this is the mock build, so its chunk is among them
  expect(before.some(isMock)).toBe(true)
  const counted = before.filter((s) => !isMock(s) && !isPlan(s))
  expect(size(counted)).toBeLessThan(WORKSPACE_BUDGET)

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

test('the plan UI is not in the entry bundle, and loads with the PR workspace within its budget', async ({
  page,
}) => {
  const scripts = collectScripts(page)
  await page.goto('/')
  await expect(page.locator('.sk-header')).toBeVisible()
  const entry = await scripts()
  expect(entry.length).toBeGreaterThan(0)
  expect(entry.filter(isPlan).map((s) => s.url)).toEqual([])

  // The markers are real: the plan's chunks carry each of them, and together they keep to their budget
  await page.goto(`/prs/${PR}`)
  await expect(page.getByRole('list', { name: 'Review units' })).toBeVisible()
  const plan = (await scripts()).filter(isPlan)
  for (const marker of PLAN_MARKERS) {
    expect(plan.some((s) => s.text.includes(marker))).toBe(true)
  }
  expect(size(plan)).toBeLessThan(PLAN_BUDGET)
})
