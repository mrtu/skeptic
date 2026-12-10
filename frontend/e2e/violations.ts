import type { Page } from '@playwright/test'

/**
 * CSP violations of every page the test opens, collected in Node: a navigation never resets them (wave UXa review,
 * UX6-2, wave UXb review, CO-7). Read from the page, a violation on `/jobs` was gone after the next `goto`. The
 * negative controls in `theme.spec.ts` and `rereview.spec.ts` show the collector sees one.
 */
export async function collectViolations(page: Page): Promise<() => Promise<string[]>> {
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
