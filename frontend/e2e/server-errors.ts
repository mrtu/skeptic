import type { Page } from '@playwright/test'

/**
 * Every response of 500 or above the page receives, from the mocks in its service worker or from the server, as
 * `<status> <method> <url>`. A smoke test ends by expecting none: a mock that throws answers 500 and the page may
 * still look right.
 */
export function collectServerErrors(page: Page): string[] {
  const errors: string[] = []
  page.on('response', (response) => {
    if (response.status() >= 500) {
      errors.push(`${response.status()} ${response.request().method()} ${response.url()}`)
    }
  })
  return errors
}
