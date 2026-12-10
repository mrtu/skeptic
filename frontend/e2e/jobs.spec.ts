import { expect, test, type Page } from '@playwright/test'
import { collectServerErrors } from './server-errors'

// UX-7: the jobs list and job pages on the production build with the MSW mocks (`yarn e2e`), under the CSP
const RUNNING = '01JEX0RVNG00000000000000R1'
const FINISHED = '01JDJOB1234567890ABCDEFG'
const STOPPED = '01JDJOB1234567890ABCDEFJ'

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

for (const theme of ['light', 'dark'] as const) {
  test(`jobs in the ${theme} theme: the list, a running review's live trace, a finished one`, async ({
    page,
  }) => {
    const violations = await collectViolations(page)
    const serverErrors = collectServerErrors(page)
    await page.emulateMedia({ colorScheme: theme })

    await page.goto('/jobs')
    await expect(page.getByRole('heading', { name: 'Jobs' })).toBeVisible()
    const table = page.getByRole('table')
    await expect(table.locator('tbody tr')).toHaveCount(5)
    await page.getByLabel('Type').selectOption('CARRY_FORWARD')
    await expect(table.locator('tbody tr')).toHaveCount(1)
    await expect(page).toHaveURL(/type=CARRY_FORWARD/)
    await page.getByLabel('Type').selectOption('')

    // A running review: its stream adds steps and the counters follow
    await page.goto(`/jobs/${RUNNING}`)
    const trace = page.getByRole('region', { name: 'Agent trace' })
    await expect(trace).toContainText('est.')
    const steps = trace.getByRole('list', { name: 'Steps' }).getByRole('listitem')
    const before = await steps.count()
    await expect.poll(() => steps.count(), { timeout: 15_000 }).toBeGreaterThan(before + 2)
    await expect(page.getByRole('list', { name: 'Stages' }).getByRole('listitem')).toHaveCount(5)

    // A finished review: final cost, a step opens its input and result, never its thinking
    await page.goto(`/jobs/${FINISHED}`)
    await expect(trace.getByTestId('trace-cost')).toHaveText('$2.45')
    const read = trace.locator('.sk-trace-step[data-kind="TOOL"]').nth(1)
    await read.getByRole('button').click()
    await expect(read.locator('pre').first()).toContainText('"file_path"')
    await expect(read).not.toContainText('MOCK THINKING')
    await page.getByText('Permission denials').click()
    await expect(page.getByRole('table')).toContainText('curl https://example.com/upload')

    // A stopped one: the failed stage is marked
    await page.goto(`/jobs/${STOPPED}`)
    await expect(page.locator('.sk-stage[data-status="failed"]')).toContainText('skill')
    await expect(page.locator('.sk-stage[data-status="failed"] .sk-stage-bar')).toHaveCSS(
      'background-color',
      theme === 'light' ? 'rgb(209, 36, 47)' : 'rgb(248, 81, 73)',
    )

    expect(await violations()).toEqual([])
    expect(serverErrors).toEqual([])
  })
}
