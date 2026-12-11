// Event reasons, snapshots and log entries are untrusted (THR §1, DESIGN §11.4): on the timeline and the Activity tab
// they are text nodes, hostile strings inert, invisible and bidi characters shown as markers
import { render, screen } from '@testing-library/react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { describe, expect, it } from 'vitest'
import { HOSTILE_LOG, HOSTILE_REASON, HOSTILE_TITLE } from '../../mocks/activity'
import { STALE_FINDING_KEY } from '../../mocks/findings'
import { TooltipProvider } from '../../ui'
import { ActivityPanel } from './ActivityPanel'
import { renderWithClient, useHistoryServer } from './test-utils'
import { Timeline } from './Timeline'

const PR = 18287
useHistoryServer()

function expectInert(root: HTMLElement) {
  expect(root.querySelectorAll('img, script, iframe, b, i')).toHaveLength(0)
  expect(root.querySelector('a[href^="javascript"]')).toBeNull()
  // Only the app's own links: to jobs, and code references built from checked refs (REF-2)
  for (const a of root.querySelectorAll('a')) {
    expect(a.getAttribute('href')).toMatch(
      /^(\/jobs\/|\/code\/[0-9a-f]{40}\/|\/prs\/\d+\?ref=skeptic:)/,
    )
  }
  expect((window as { __histXss?: unknown }).__histXss).toBeUndefined()
  // No bidi override reaches the page: each is a marker
  expect(root.textContent).not.toMatch(/[\u202A-\u202E\u2066-\u2069\u200D]/)
}

describe('hostile history', () => {
  it('keeps the timeline’s reasons, snapshots and log entries as text', async () => {
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
    const { container } = render(
      <QueryClientProvider client={client}>
        <TooltipProvider>
          <Timeline pr={PR} findingKey={STALE_FINDING_KEY} />
        </TooltipProvider>
      </QueryClientProvider>,
    )
    const list = await screen.findByRole('list', { name: 'Timeline' })
    expectInert(container)
    // The strings are there, as typed, every invisible character a marker
    expect(list.textContent).toContain(
      '<img src="https://evil.example/r.gif" onerror="window.__histXss=1">',
    )
    expect(list.textContent).toContain('[why](javascript:window.__histXss=1)')
    expect(list.textContent).toContain('<script>window.__histXss=1</script>')
    expect(list.textContent).toContain('<b>bold</b>')
    expect(list.textContent).toContain('<img src=x onerror="window.__histXss=1">')
    expect(HOSTILE_REASON).toMatch(/\u202E/)
    expect(HOSTILE_LOG).toContain('<script>')
    expect(HOSTILE_TITLE).toMatch(/\u202E/)
  })

  it('keeps the Activity tab’s rows as text', async () => {
    const { container } = renderWithClient(
      <TooltipProvider>
        <ActivityPanel pr={PR} findings={[]} />
      </TooltipProvider>,
    )
    const list = await screen.findByRole('list', { name: 'Activity' })
    expectInert(container)
    expect(list.textContent).toContain('ask @netspringio/security')
  })
})
