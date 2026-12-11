import { expect, test, type Page } from '@playwright/test'
import { mkdirSync } from 'node:fs'
import { join } from 'node:path'
import { collectServerErrors } from './server-errors'
import { collectViolations } from './violations'

// A security check must pass every run: no retry may hide a violation (wave UXb review, CO-7)
test.describe.configure({ retries: 0 })

// The call graph of src/mocks/flow.ts, served by MSW in the production build (`yarn e2e`)
const HEAD = 'f10e000000000000000000000000000000000001'
const BASE = 'f10e000000000000000000000000000000000002'
const PR = 18400
const P = 'io.netspring.polymon.experiments'
const SAVE = `${P}.ExperimentService#save(${P}.Experiment,${P}.OrgId)`
const FLOW_URL = `/flow/${HEAD}?symbol=${encodeURIComponent(SAVE)}&base=${BASE}&pr=${PR}`

/** React Flow's class names: a script that carries them is React Flow. */
const REACT_FLOW_MARKER = 'react-flow__renderer'
/** ELK's worker script, by its file name. */
const ELK_WORKER = /elk-worker\.min-[\w-]+\.js$/

function collectScripts(page: Page) {
  const scripts = new Map<string, Promise<string>>()
  page.on('response', (response) => {
    if (response.url().endsWith('.js'))
      scripts.set(
        response.url(),
        response.text().catch(() => ''),
      )
  })
  return async () =>
    Promise.all([...scripts].map(async ([url, text]) => ({ url, text: await text })))
}

const node = (page: Page, text: string) => page.locator('.flow-node', { hasText: text })

test('React Flow and ELK load with the Flow view, not with the entry bundle', async ({ page }) => {
  const scripts = collectScripts(page)
  await page.goto('/')
  await expect(page.locator('.sk-header')).toBeVisible()
  const before = await scripts()
  expect(before.length).toBeGreaterThan(0)
  expect(before.filter((s) => s.text.includes(REACT_FLOW_MARKER)).map((s) => s.url)).toEqual([])
  expect(before.filter((s) => ELK_WORKER.test(s.url)).map((s) => s.url)).toEqual([])

  await page.goto(FLOW_URL)
  await expect(node(page, 'saveExperiment')).toBeVisible()
  const after = await scripts()
  expect(after.some((s) => s.text.includes(REACT_FLOW_MARKER))).toBe(true)
  // ELK ran in its same-origin worker
  expect(after.some((s) => ELK_WORKER.test(s.url))).toBe(true)
})

test('open a flow, expand a node and record a path, with no CSP violation', async ({ page }) => {
  const violations = await collectViolations(page)
  const serverErrors = collectServerErrors(page)
  const remote: string[] = []
  page.on('request', (request) => {
    if (!request.url().startsWith(`http://127.0.0.1:${process.env.E2E_PORT}/`))
      remote.push(request.url())
  })

  const response = await page.goto(FLOW_URL)
  expect(response?.headers()['content-security-policy']).toContain("script-src 'self'")

  // The entry points, named by their display names, and the traced symbol
  for (const name of [
    'saveExperiment',
    'POST /api/experiments/import',
    'Scheduled task in ExperimentCleanupJob#start',
    'ExperimentServiceTest#savesPerOrg',
  ]) {
    await expect(node(page, name)).toBeVisible()
  }
  await expect(node(page, 'ExperimentService.save(Experiment, OrgId)')).toHaveClass(
    /flow-change-modified/,
  )
  await expect(node(page, 'CommonFetchers.sync(Function)')).toContainText('wraps 571')
  // The edges: added green, removed red, by name dashed, dispatch with its "via"
  await expect(page.locator('.react-flow__edge.flow-edge-added')).toHaveCount(2)
  await expect(page.locator('.react-flow__edge.flow-edge-removed')).toHaveCount(1)
  await expect(page.locator('.react-flow__edge.flow-edge-name')).toHaveCount(1)
  await expect(page.getByText('via ExperimentStore.save(Experiment, OrgId)')).toBeVisible()
  // The hostile display name is text
  await expect(node(page, 'ExperimentSeeder <img')).toBeVisible()
  expect(await page.evaluate(() => 'flowXss' in window || '__flowXss' in window)).toBe(false)

  // Expand: the guard's callees
  await node(page, 'OrgGuard.require(OrgId, Experiment)')
    .getByRole('button', { name: /Show callees of OrgGuard/ })
    .click()
  await expect(node(page, 'OrgId.equals(Object)')).toBeVisible()
  await expect(node(page, 'TenantViolation.<init>(String)')).toBeVisible()

  // Record the GraphQL path
  await page
    .locator('.flow-path', { hasText: 'GraphQL mutation saveExperiment' })
    .getByRole('button', { name: 'Record this path' })
    .click()
  const dialog = page.getByRole('dialog', { name: 'Record this path' })
  await expect(dialog.getByLabel('Module')).toHaveValue('polymon')
  await dialog.getByLabel('Question').fill('How does the GraphQL save reach the service?')
  await dialog.getByRole('button', { name: 'Record as a flow proposal' }).click()
  await expect(dialog.getByText(/Recorded as proposal flow-1 for module polymon/)).toBeVisible()
  await dialog.getByRole('button', { name: 'Close' }).first().click()

  expect(await violations()).toEqual([])
  expect(serverErrors).toEqual([])
  expect(remote).toEqual([])
})

// Screenshots for review, in both themes: only when FLOW_SCREENSHOTS names a directory
const SHOTS = process.env.FLOW_SCREENSHOTS
for (const theme of ['light', 'dark'] as const) {
  test(`screenshots in ${theme}`, async ({ page }) => {
    test.skip(!SHOTS, 'FLOW_SCREENSHOTS is not set')
    mkdirSync(SHOTS!, { recursive: true })
    const violations = await collectViolations(page)
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.emulateMedia({ colorScheme: theme })
    await page.goto(FLOW_URL)
    await expect(node(page, 'CommonFetchers.sync(Function)')).toContainText('wraps 571')
    await page.waitForTimeout(500)
    await page.screenshot({ path: join(SHOTS!, `flow-${theme}.png`) })

    await node(page, 'OrgGuard.require(OrgId, Experiment)')
      .getByRole('button', { name: /Show callees of OrgGuard/ })
      .click()
    await expect(node(page, 'OrgId.equals(Object)')).toBeVisible()
    await node(page, 'OrgGuard.require(OrgId, Experiment)').locator('.flow-node-main').click()
    await page.waitForTimeout(500)
    await page.screenshot({ path: join(SHOTS!, `flow-expanded-${theme}.png`) })

    // Close-ups: the wrapper, and the dashed by-name edge with the dispatch "via"
    await page
      .locator('.flow-canvas')
      .screenshot({ path: join(SHOTS!, `flow-canvas-${theme}.png`) })

    // A narrow pane, as in the PR workspace's right pane: the first view centres on the traced symbol, readable
    await page.setViewportSize({ width: 560, height: 900 })
    await page.goto(FLOW_URL)
    await expect(node(page, 'CommonFetchers.sync(Function)')).toContainText('wraps 571')
    await page.waitForTimeout(800)
    await page.screenshot({ path: join(SHOTS!, `flow-narrow-${theme}.png`) })

    // A state with no graph, said plainly
    await page.goto(
      `/flow/f10e000000000000000000000000000000000003?symbol=${encodeURIComponent(SAVE)}`,
    )
    await expect(page.getByText(/is not indexed/)).toBeVisible()
    await page.screenshot({ path: join(SHOTS!, `flow-not-indexed-${theme}.png`) })

    expect(await violations()).toEqual([])
  })
}
