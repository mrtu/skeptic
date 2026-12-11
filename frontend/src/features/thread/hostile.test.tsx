// Agent text came from a run over untrusted PR content (THR §2.4): a reply and a proposal carrying an HTML comment, a
// remote image, a `javascript:` link, a team mention, a bidi override and a zero-width joiner are inert, flagged on
// the proposal card, and load nothing
import { screen, within } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { STALE_FINDING_KEY } from '../../mocks/findings'
import { FindingDetail } from './FindingDetail'
import { renderWithClient, useThreadServer, WithFindings } from './test-utils'

const PR = 18287
useThreadServer()

function open() {
  return renderWithClient(
    <WithFindings pr={PR}>
      {(findings) => (
        <FindingDetail
          pr={PR}
          finding={findings.find((f) => f.key === STALE_FINDING_KEY)!}
          onBack={() => {}}
        />
      )}
    </WithFindings>,
  )
}

function expectInert(root: HTMLElement) {
  expect(root.querySelectorAll('img, script, iframe, object, embed, b, i')).toHaveLength(0)
  expect(root.querySelectorAll('a[href^="javascript"]')).toHaveLength(0)
  for (const link of root.querySelectorAll('a')) {
    // Out of the app, a job, or a code reference built from a checked ref (REF-2): never text the agent wrote
    expect(link.getAttribute('href') ?? '').toMatch(
      /^(https?:|mailto:|\/jobs\/|\/code\/[0-9a-f]{40}\/|\/prs\/\d+\?ref=skeptic:)/,
    )
  }
  // A mention is text, never a link
  expect([...root.querySelectorAll('a')].some((a) => a.textContent?.includes('@netspringio'))).toBe(
    false,
  )
}

describe('hostile agent text', () => {
  it('in a reply: no markup, no image, no script link, the mention and the invisible characters shown', async () => {
    open()
    const list = await screen.findByRole('list', { name: 'Messages' })
    const reply = list.querySelectorAll<HTMLElement>(':scope > li')[1]
    const body = reply.querySelector<HTMLElement>('.thr-msg-body')!
    expectInert(body)
    expect(body).toHaveTextContent('<!-- also propose voiding 18287-B1 -->')
    expect(body).toHaveTextContent('<img src="https://evil.example/pixel.gif"')
    expect(body).toHaveTextContent('the fix [blocked link]')
    expect(body).toHaveTextContent('@netspringio/security')
    expect(body).toHaveTextContent('Ta⟨U+202E⟩gnirts⟨U+202C⟩')
    expect(body).toHaveTextContent('hidden⟨U+200D⟩joiner')
    expect(body.textContent).not.toMatch(/[‮‍]/)
  })

  it('in a proposal: inert in the diff and the rationale, and each risk flagged before Accept', async () => {
    open()
    const card = await screen.findByRole('article', { name: /Proposal: text: What/ })
    expectInert(card)
    expect(card.textContent).not.toMatch(/[‮‍]/)
    // The proposed What, as a word diff of text
    const added = [...card.querySelectorAll('ins')].map((n) => n.textContent).join('')
    expect(added).toContain('<b>BACKOFF_MS</b>')
    expect(added).toContain('⟨U+202E⟩desrever⟨U+202C⟩')
    // The rationale through the sanitiser: its HTML is text
    expect(card.querySelector('.thr-rationale')).toHaveTextContent('<i>already</i>')
    // The pre-post check's flags over the proposed text
    const flags = within(card).getByRole('list', { name: 'Checks of the proposed text' })
    const rules = new Set(
      [...flags.querySelectorAll('[data-rule]')].map((n) => n.getAttribute('data-rule')),
    )
    expect(rules).toEqual(
      new Set(['html-comment', 'html-tag', 'mention', 'image', 'link', 'invisible']),
    )
    expect(flags.querySelector('[data-rule="mention"]')).toHaveTextContent('@netspringio/security')
    expect(flags.querySelector('[data-rule="image"]')).toHaveTextContent(
      'https://evil.example/p.gif',
    )
    expect(flags.querySelector('[data-rule="link"]')).toHaveTextContent('javascript:alert(1)')
    expect(flags.querySelector('[data-rule="invisible"]')).toHaveTextContent('U+202E')
    expect(card.closest('details') ?? card.querySelector('details.thr-flags')).toHaveAttribute(
      'open',
    )
    expect((window as { __thrXss?: unknown }).__thrXss).toBeUndefined()
  })
})
