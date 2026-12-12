import { expect, test, type Locator, type Page } from '@playwright/test'
import { mkdirSync } from 'node:fs'
import { join } from 'node:path'
import {
  FLOW_NOTE_TEXTS,
  HOSTILE_ANNOTATION_MARK,
  UNCHANGED_NOTE_PATH,
  UNCHANGED_NOTE_TITLE,
} from '../src/mocks/annotations'
import { DIFF_MOCK_HEAD } from '../src/mocks/diff'
import { FLOW, FLOW_MOCK_BASE, FLOW_MOCK_HEAD, FLOW_MOCK_PR } from '../src/mocks/flow'
import { collectServerErrors } from './server-errors'
import { collectViolations } from './violations'

// A security check must pass every run: no retry may hide a violation (wave UXb review, CO-7)
test.describe.configure({ retries: 0 })

// REF-5: graph notes and stage notes on the Flow view, the code screen and the time line, and "Add a note", on the
// production build under the CSP of contracts/csp.txt. The Flow mock PR's page (src/mocks/annotations.ts) has notes on
// methods and calls, one by the user, one hostile; the forty-file PR has notes in a file it does not change
const FLOW_URL = `/flow/${FLOW_MOCK_HEAD}?symbol=${encodeURIComponent(FLOW.save)}&base=${FLOW_MOCK_BASE}&pr=${FLOW_MOCK_PR}`
const PR = 18340
const CODE_URL = `/code/${DIFF_MOCK_HEAD}/${UNCHANGED_NOTE_PATH}?pr=${PR}`

const SHOTS = process.env.REF5_SHOTS
async function shot(target: Locator | Page, name: string) {
  if (!SHOTS) return
  mkdirSync(SHOTS, { recursive: true })
  await target.screenshot({ path: join(SHOTS, name) })
}

const node = (page: Page, symbol: string) =>
  page.locator(`.flow-node[data-symbol="${symbol.replace(/"/g, '\\"')}"]`)
const callMarks = (page: Page, caller: string, callee: string) =>
  page.locator(`.flow-edge-marks[data-edge="call:${caller}->${callee}"]`)

test('notes on the Flow view: labels on nodes and calls, a call selected from its note, a note added', async ({
  page,
}) => {
  const violations = await collectViolations(page)
  const serverErrors = collectServerErrors(page)
  await page.setViewportSize({ width: 1440, height: 900 })
  await page.goto(FLOW_URL)

  // A method's note and stage note under its name, an impacted point as a chip
  const save = node(page, FLOW.save)
  await expect(save.getByText(FLOW_NOTE_TEXTS.method)).toBeVisible()
  await expect(save.locator('.flow-mark[data-kind="stage-note"]')).toBeVisible()
  await expect(save.getByRole('img', { name: '1 impacted point' })).toBeVisible()

  // Notes on calls, on their edges: the guard call's, and the DAO call's two
  const guardCall = callMarks(page, FLOW.save, FLOW.guard)
  await expect(
    guardCall.getByRole('button', { name: /Only when the experiment is new/ }),
  ).toBeVisible()
  await expect(callMarks(page, FLOW.save, FLOW.daoSave).locator('[data-kind]')).toHaveCount(2)

  // A note's label selects its call: the edge drawn selected, its notes and its site listed
  await guardCall.getByRole('button').first().click()
  const call = page.getByLabel('Selected call')
  await expect(
    call.getByRole('link', { name: /Call site: ExperimentService.java:43/ }),
  ).toBeVisible()
  await expect(page.locator('.react-flow__edge.flow-edge-selected')).toHaveCount(1)

  // A note added on the call, drawn on its edge once saved
  await call.getByRole('button', { name: /^Add a note on / }).click()
  const form = call.getByRole('form', { name: /^Add a note on / })
  await form.getByRole('combobox', { name: 'Kind of note' }).selectOption('EFFECT')
  await form.getByRole('textbox', { name: 'Note' }).fill('Logs the refusal')
  await form.getByRole('button', { name: 'Save note' }).click()
  await expect(call.getByText('Note saved')).toBeVisible()
  await expect(guardCall.getByRole('button', { name: /Logs the refusal/ })).toBeVisible()

  // The hostile note is on the guard's own call: drawn as text once the guard is expanded
  await node(page, FLOW.guard)
    .getByRole('button', { name: /Show callees of OrgGuard/ })
    .click()
  const hostile = callMarks(page, FLOW.guard, FLOW.violation)
  await expect(hostile).toContainText('<img src=x onerror=')
  expect(await hostile.locator('img').count()).toBe(0)
  expect(
    await page.evaluate(
      (mark) => (window as unknown as Record<string, unknown>)[mark],
      HOSTILE_ANNOTATION_MARK.split('.')[1]!,
    ),
  ).toBeUndefined()

  expect(await violations()).toEqual([])
  expect(serverErrors).toEqual([])
})

test("the code screen with ?pr= shows the PR's notes in a file the PR does not change", async ({
  page,
}) => {
  const violations = await collectViolations(page)
  const serverErrors = collectServerErrors(page)
  await page.goto(CODE_URL)
  await expect(page.getByLabel('Annotations on this file')).toContainText(
    `2 annotations from PR #${PR} on this file`,
  )
  // The method's note as a zone under its declaration, and gutter marks
  const zone = page.locator('.code-zone-host [data-annotation="graph-note:gn-unchanged-0"]')
  await expect(zone).toContainText(UNCHANGED_NOTE_TITLE)
  await expect(
    page.locator('.code-zone-host [data-annotation="graph-note:gn-unchanged-1"]'),
  ).toBeVisible()
  await expect(page.locator('.ann-glyph').first()).toBeVisible()
  expect(await violations()).toEqual([])
  expect(serverErrors).toEqual([])
})

test("the PR's Activity lists its graph and stage notes by kind", async ({ page }) => {
  const violations = await collectViolations(page)
  await page.goto(`/prs/${PR}?tab=activity`)
  const list = page.getByRole('list', { name: 'Activity' })
  await expect(list.locator('li[data-kind="graph-note"]').first()).toBeVisible()
  await expect(list.locator('li[data-kind="stage-note"]').first()).toBeVisible()
  const user = list.locator('li[data-annotation="graph-note:gn-unchanged-1"]')
  await expect(user.getByRole('img', { name: 'Written by you' })).toBeVisible()
  await expect(user.getByText('The answer is cached per org')).toBeVisible()
  expect(await violations()).toEqual([])
})

// Screenshots for review, in both themes: only when REF5_SHOTS names a directory
for (const theme of ['light', 'dark'] as const) {
  test(`REF-5 screenshots in ${theme}`, async ({ page }) => {
    test.skip(!SHOTS, 'REF5_SHOTS is not set')
    const violations = await collectViolations(page)
    await page.emulateMedia({ colorScheme: theme })

    // The Flow view with notes on nodes and edges, zoomed on the traced method
    await page.setViewportSize({ width: 1440, height: 900 })
    await page.goto(FLOW_URL)
    await expect(node(page, FLOW.save).getByText(FLOW_NOTE_TEXTS.method)).toBeVisible()
    await page.waitForTimeout(600)
    await shot(page, `flow-notes-${theme}.png`)
    await page
      .locator('.flow-canvas')
      .screenshot({ path: join(SHOTS!, `flow-notes-canvas-${theme}.png`) })

    // The "Add a note" form, on a selected method
    await node(page, FLOW.copier).locator('.flow-node-main').click()
    const details = page.getByLabel('Selected symbol')
    await details.getByRole('button', { name: /^Add a note on / }).click()
    await details
      .getByRole('textbox', { name: 'Note' })
      .fill('Only for drafts copied within one org')
    await page.waitForTimeout(200)
    await shot(details, `add-note-${theme}.png`)
    await shot(page, `add-note-page-${theme}.png`)

    // The code screen with the PR's annotations, in a file the PR does not change
    await page.goto(CODE_URL)
    await expect(page.locator('.code-zone-host').first()).toBeVisible()
    await page.waitForTimeout(600)
    await shot(page, `code-annotations-${theme}.png`)

    // A time line row for a graph note, in the PR's Activity
    await page.goto(`/prs/${PR}?tab=activity`)
    const row = page.locator('li[data-annotation="graph-note:gn-unchanged-1"]')
    await expect(row).toBeVisible()
    await row.scrollIntoViewIfNeeded()
    await page.waitForTimeout(300)
    const box = (await page.getByRole('list', { name: 'Activity' }).boundingBox())!
    await page.screenshot({
      path: join(SHOTS!, `timeline-notes-${theme}.png`),
      clip: { x: box.x, y: box.y, width: box.width, height: Math.min(box.height, 520) },
    })
    await shot(row, `timeline-graph-note-${theme}.png`)

    expect(await violations()).toEqual([])
  })
}
