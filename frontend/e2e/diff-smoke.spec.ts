import { expect, test } from '@playwright/test'
import { collectServerErrors } from './server-errors'
import { collectViolations } from './violations'

// A security check must pass every run: no retry may hide a violation (wave UXb review, CO-7)
test.describe.configure({ retries: 0 })

// The 40-file mock PR from src/mocks/diff.ts, served by MSW in the production build (`yarn e2e`)
const PR = 18340
const HEAD = 'c0ffee0000000000000000000000000000018340'
const BASE = 'ba5e000000000000000000000000000000018340'
const FILES = 40
const BLOCKER_PATH =
  'polymon/src/main/java/io/netspring/polymon/experiments/Experiment00Service.java'
const FOCUS_PATH = 'polymon/src/test/java/io/netspring/polymon/experiments/Experiment12Service.java'

test('the workspace diff loads, scrolls, focuses a file and shows finding zones', async ({
  page,
}) => {
  const violations = await collectViolations(page)
  const serverErrors = collectServerErrors(page)
  const remote: string[] = []
  page.on('request', (request) => {
    if (!request.url().startsWith(`http://127.0.0.1:${process.env.E2E_PORT}/`))
      remote.push(request.url())
  })

  const response = await page.goto(`/prs/${PR}`)
  expect(response?.headers()['content-security-policy']).toContain("script-src 'self'")
  await expect(page.locator('.pr-header h1')).toContainText(`PR #${PR}`)

  // Loads: the tree places every changed file in the repository and the first file's light diff renders
  const tree = page.getByRole('tree', { name: 'Files' })
  await expect(tree.locator('.tree-changed')).toHaveCount(FILES)
  await expect(page.locator('section.file-diff')).toHaveCount(FILES)
  // The very first file is marked viewed, so it starts collapsed
  const first = page.locator('section.file-diff').first()
  await expect(first.getByRole('checkbox', { name: 'Viewed' })).toBeChecked()
  await expect(first.locator('table.light-diff')).toHaveCount(0)
  const second = page.locator('section.file-diff').nth(1)
  await expect(second.locator('table.light-diff')).toBeVisible()

  // Lazy mounting: far files have no diff until scrolled to
  const last = page.locator('section.file-diff').last()
  await expect(last.locator('table.light-diff')).toHaveCount(0)
  await last.scrollIntoViewIfNeeded()
  await expect(last.locator('table.light-diff')).toBeVisible()

  // A finding zone sits in the light diff, and selects the finding in the right pane
  const blockerFile = page.locator(`section.file-diff[data-path="${BLOCKER_PATH}"]`)
  const blocker = blockerFile.locator('.light-diff-zone .diff-zone-blocker')
  // A jump across the stack mounts the files around the landing place, which settle their heights a moment later
  await expect(async () => {
    await blockerFile.scrollIntoViewIfNeeded()
    await expect(blocker).toContainText('Missing org scope on experiment lookup')
    await blocker
      .getByRole('button', { name: 'Missing org scope on experiment lookup' })
      .click({ timeout: 2000 })
  }).toPass({ timeout: 15_000 })
  await expect(page.locator('.finding-row.selected')).toContainText(
    'Missing org scope on experiment lookup',
  )
  await expect(page.locator('.finding-panel')).toBeVisible()

  // Focus: picking a file in the tree jumps to it and opens it in Monaco, with the finding as a view zone
  await tree.getByTitle(FOCUS_PATH).click()
  const focused = page.locator(`section.file-diff[data-path="${FOCUS_PATH}"]`)
  await expect(focused).toHaveClass(/focused/)
  await expect(focused.locator('.monaco-diff-editor')).toBeVisible()
  await expect(focused.locator('.diff-zone-host .diff-zone-finding')).toContainText(
    'Extract the retry policy',
  )
  await expect(page.locator('.monaco-diff-editor')).toHaveCount(1)

  // Hostile strings stayed text
  await expect(page.getByText('<b>Unescaped</b> title stays text').first()).toBeAttached()
  expect(
    await page.evaluate(() => (window as unknown as { __diffXss?: boolean }).__diffXss),
  ).toBeUndefined()

  // Code navigation in the diff (UI-4): F12 on a call in the head side lands on the code screen
  const line = focused.locator('.editor.modified .view-line', { hasText: 'computeNew' }).first()
  await expect(line).toBeVisible()
  // A mouse click does not scroll: the line must be in the viewport first. The jump keeps the file in place while
  // the files above it settle (U8-1), and Monaco draws its lines again as it moves: until then a line may go
  let box: { x: number; y: number; width: number; height: number } | null = null
  await expect(async () => {
    await line.scrollIntoViewIfNeeded({ timeout: 2000 })
    box = await line.boundingBox()
    expect(box).not.toBeNull()
  }).toPass({ timeout: 15_000 })
  if (!box) throw new Error('No line to click')
  const text = (await line.textContent()) ?? ''
  const at = text.indexOf('computeNew')
  await page.mouse.click(box.x + ((at + 3) * box.width) / text.length, box.y + box.height / 2)
  await page.keyboard.press('F12')
  // With the merge-base to compare with, as "View the file" has it (N21-8)
  await expect(page).toHaveURL(new RegExp(`/code/${HEAD}/${FOCUS_PATH}\\?base=${BASE}#L1`))
  await expect(page.locator('.code-path')).toHaveText(FOCUS_PATH)
  await expect(page.getByRole('button', { name: /^Compare with base/ })).toBeVisible()
  // The trail keeps the PR page it left, and Back returns to it (UI4-4)
  const trail = page.getByRole('navigation', { name: 'Trail' })
  await expect(trail.locator('li')).toHaveCount(2)
  await expect(trail.locator('li').first()).toContainText(`PR #${PR}`)
  await trail.getByRole('button', { name: 'Back' }).click()
  await expect(page).toHaveURL(new RegExp(`/prs/${PR}$`))
  await expect(page.locator('.pr-header h1')).toContainText(`PR #${PR}`)

  expect(remote).toEqual([])
  expect(serverErrors).toEqual([])
  expect(await violations()).toEqual([])
})
