import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { fireEvent, render, screen } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import type { components } from '../../../api/schema'
import {
  CodeRefResolverContext,
  formatCodeRef,
  type CodeRef,
  type CodeRefResolver,
  type Resolution,
} from '../../refs'
import { FindingPanel, reviewHead, stepRef } from './FindingPanel'

type Finding = components['schemas']['Finding']

const HEAD = 'a3b79471234567890abcdef1234567890abcdef1'
const RLO = String.fromCodePoint(0x202e)

const finding: Finding = {
  key: 'K1',
  pr: 1,
  severity: 'WARNING',
  title: 'Flow',
  introduced: 'INTRODUCED',
  origin: 'FILE',
  status: 'OPEN',
  anchors: [
    {
      commit: HEAD,
      path: 'a/Handler.java',
      side: 'HEAD',
      lines: { start: 10, end: 12 },
      role: 'PRIMARY',
      derived: false,
    },
  ],
  flow: [
    { path: 'a/Handler.java', line: 10, note: `Starts here ${RLO}evil`, computed: false },
    { symbol: 'io.x.Store#save(io.x.E)', note: 'Saves', computed: true },
    { path: 'a/Gone.java', note: 'A whole file', computed: false },
  ],
  pendingEdits: [],
}

function mount(
  f: Finding,
  resolve: (ref: CodeRef) => Resolution = (r) => ({ state: 'current', at: r }),
) {
  const opened: { ref: CodeRef; options: unknown }[] = []
  const resolver: CodeRefResolver = {
    resolve,
    lookup: async (r) => resolve(r),
    href: (r) => `/prs/1?ref=${formatCodeRef(r)}`,
    codeScreenHref: () => undefined,
    eager: false,
    open: vi.fn(async (ref, options) => {
      opened.push({ ref, options })
      return resolve(ref)
    }),
  }
  render(
    <QueryClientProvider client={new QueryClient()}>
      <CodeRefResolverContext.Provider value={resolver}>
        <FindingPanel finding={f} />
      </CodeRefResolverContext.Provider>
    </QueryClientProvider>,
  )
  return opened
}

describe('FindingPanel references', () => {
  it('makes every flow step with a path or a symbol a link, at the review head (FIX-36)', () => {
    const opened = mount(finding)
    const one = screen.getByRole('link', { name: 'Flow step 1: a/Handler.java:10' })
    fireEvent.click(one)
    expect(opened[0].ref).toEqual({
      commit: HEAD,
      side: 'HEAD',
      path: 'a/Handler.java',
      lines: { start: 10, end: 10 },
    })
    fireEvent.click(screen.getByRole('link', { name: 'Flow step 2: Store.save(E)' }))
    expect(opened[1].ref).toEqual({ commit: HEAD, side: 'HEAD', symbol: 'io.x.Store#save(io.x.E)' })
    expect(screen.getByRole('link', { name: 'Flow step 3: a/Gone.java' })).toBeTruthy()
  })

  it('lands an anchor on its zone, and Tab reaches each reference in order', () => {
    const opened = mount(finding)
    const links = screen.getAllByRole('link')
    expect(links.map((l) => l.getAttribute('aria-label'))).toEqual([
      'Primary anchor: a/Handler.java:10-12',
      'Flow step 1: a/Handler.java:10',
      'Flow step 2: Store.save(E)',
      'Flow step 3: a/Gone.java',
    ])
    // Real links: in the tab order without a tabindex
    for (const l of links) expect(l).toHaveAttribute('href')
    fireEvent.click(links[0])
    expect(opened[0].options).toEqual({ zone: 'finding:K1:0' })
  })

  it('keeps the note as text with bidi controls shown, and the computed badge', () => {
    mount(finding)
    expect(screen.getByText('Starts here ⟨U+202E⟩evil')).toBeTruthy()
    expect(screen.getByText('computed')).toBeTruthy()
  })

  it('shows a step it cannot open as text with the reason, never a dead button', () => {
    mount(finding, (r) =>
      r.path
        ? { state: 'current', at: r }
        : { state: 'unresolved', reason: 'The index is not ready' },
    )
    expect(screen.queryByRole('link', { name: /Flow step 2/ })).toBeNull()
    expect(screen.getByLabelText('Flow step 2: Store.save(E), The index is not ready')).toBeTruthy()
    expect(screen.queryByRole('button')).toBeNull()
  })

  it('makes steps text when the finding has no head-side anchor to date them', () => {
    const noHead = { ...finding, anchors: [] }
    expect(reviewHead(noHead)).toBeUndefined()
    expect(stepRef(finding.flow[0], undefined)).toBeUndefined()
    mount(noHead)
    expect(screen.queryAllByRole('link')).toEqual([])
    expect(screen.getByText('a/Handler.java:10')).toBeTruthy()
  })
})
