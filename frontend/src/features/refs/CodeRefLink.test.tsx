import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { useMemo, type ReactNode } from 'react'
import { describe, expect, it, vi } from 'vitest'
import { DIFF_MOCK_BASE, DIFF_MOCK_HEAD, DIFF_MOCK_PR, diffMockFile } from '../../mocks/diff'
import { ANNOTATION_MOCK_ITEMS, ANNOTATION_OLD_HEAD } from '../../mocks/annotations'
import { FLOW } from '../../mocks/flow'
import { buildCodeRef, formatCodeRef, parseCodeRef, type CodeRef } from './codeRef'
import { CodeRefLink } from './CodeRefLink'
import { RefNotice } from './RefNotice'
import type { Resolution } from './resolve'
import { CodeRefResolverContext, type CodeRefResolver } from './resolver'
import { useWorkspaceRefResolver, type WorkspaceRefActions } from './useWorkspaceRefResolver'

const HEAD = DIFF_MOCK_HEAD
const ref = (fields: Partial<CodeRef>): CodeRef =>
  buildCodeRef({ commit: HEAD, side: 'HEAD', ...fields })!

function fake(resolution: Resolution, overrides: Partial<CodeRefResolver> = {}): CodeRefResolver {
  return {
    resolve: () => resolution,
    lookup: async () => resolution,
    href: (r) => `/prs/1?ref=${formatCodeRef(r)}`,
    codeScreenHref: () => '/code/x/y',
    open: vi.fn(async () => resolution),
    eager: false,
    ...overrides,
  }
}

function withResolver(resolver: CodeRefResolver, node: ReactNode) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  return render(
    <QueryClientProvider client={client}>
      <CodeRefResolverContext.Provider value={resolver}>{node}</CodeRefResolverContext.Provider>
    </QueryClientProvider>,
  )
}

describe('CodeRefLink', () => {
  const lines = ref({ path: 'polymon/a/ExperimentService.java', lines: { start: 201, end: 212 } })

  it('is a real link with the ref in its href and the one label', () => {
    withResolver(fake({ state: 'current', at: lines }), <CodeRefLink codeRef={lines} />)
    const link = screen.getByRole('link', { name: 'ExperimentService.java:201-212' })
    expect(link.tagName).toBe('A')
    expect(link.getAttribute('href')).toBe(`/prs/1?ref=${formatCodeRef(lines)}`)
    expect(
      parseCodeRef(new URL(link.getAttribute('href')!, 'http://x').searchParams.get('ref')),
    ).toEqual(lines)
  })

  it('opens through the resolver on a plain click, with its zone, and never follows the href', () => {
    const resolver = fake({ state: 'current', at: lines })
    withResolver(resolver, <CodeRefLink codeRef={lines} zone="hint:1" what="Hint" />)
    const link = screen.getByRole('link', { name: 'Hint: ExperimentService.java:201-212' })
    const click = new MouseEvent('click', { bubbles: true, cancelable: true, button: 0 })
    act(() => void link.dispatchEvent(click))
    expect(click.defaultPrevented).toBe(true)
    expect(resolver.open).toHaveBeenCalledWith(lines, { zone: 'hint:1' })
  })

  it('opens the code screen on ⌘-click and Ctrl-click (Q2)', () => {
    const resolver = fake({ state: 'current', at: lines })
    withResolver(resolver, <CodeRefLink codeRef={lines} />)
    const link = screen.getByRole('link')
    fireEvent.click(link, { metaKey: true })
    fireEvent.click(link, { ctrlKey: true })
    expect(resolver.open).toHaveBeenNthCalledWith(1, lines, { codeScreen: true })
    expect(resolver.open).toHaveBeenNthCalledWith(2, lines, { codeScreen: true })
  })

  it('leaves a middle-click and a shift-click to the browser: a new tab or window at the href', () => {
    const resolver = fake({ state: 'current', at: lines })
    withResolver(resolver, <CodeRefLink codeRef={lines} />)
    const link = screen.getByRole('link')
    const middle = new MouseEvent('click', { bubbles: true, cancelable: true, button: 1 })
    act(() => void link.dispatchEvent(middle))
    const shift = new MouseEvent('click', { bubbles: true, cancelable: true, shiftKey: true })
    act(() => void link.dispatchEvent(shift))
    expect(middle.defaultPrevented).toBe(false)
    expect(shift.defaultPrevented).toBe(false)
    expect(resolver.open).not.toHaveBeenCalled()
  })

  it('says moved, stale and lost beside the label, with the reason in its name', () => {
    const { rerender } = withResolver(
      fake({ state: 'moved', at: lines, reason: 'Moved from :198 at c0ffee0' }),
      <CodeRefLink codeRef={lines} />,
    )
    expect(
      screen.getByRole('link', { name: 'ExperimentService.java:201-212 (moved)' }),
    ).toHaveAttribute('data-state', 'moved')
    for (const [state, word] of [
      ['stale', 'stale'],
      ['lost', 'lost'],
      ['changed', 'code changed'],
    ] as const) {
      rerender(
        <QueryClientProvider client={new QueryClient()}>
          <CodeRefResolverContext.Provider value={fake({ state, at: lines })}>
            <CodeRefLink codeRef={lines} />
          </CodeRefResolverContext.Provider>
        </QueryClientProvider>,
      )
      expect(screen.getByText(word)).toHaveClass('ref-link-state')
    }
  })

  it('is text with the reason, never a dead button, when there is nothing to open', () => {
    const symbol = ref({ symbol: 'io.x.Gone#gone()' })
    withResolver(
      fake({ state: 'unresolved', reason: 'The index has no declaration of this symbol' }),
      <CodeRefLink codeRef={symbol} />,
    )
    expect(screen.queryByRole('link')).toBeNull()
    expect(screen.queryByRole('button')).toBeNull()
    const text = screen.getByLabelText('Gone.gone(), The index has no declaration of this symbol')
    expect(text.tagName).toBe('SPAN')
    expect(text).toHaveAttribute('tabindex', '0')
  })

  it('renders its content as plain text when the fields make no ref', () => {
    withResolver(
      fake({ state: 'current' }),
      <CodeRefLink codeRef={undefined}>a.java:1</CodeRefLink>,
    )
    expect(screen.queryByRole('link')).toBeNull()
    expect(screen.getByText('a.java:1').tagName).toBe('SPAN')
  })

  it('shows hostile paths as text, invisible characters as markers', () => {
    const hostile = {
      commit: HEAD,
      side: 'HEAD' as const,
      path: `docs/<img src=x onerror=alert(1)>${String.fromCodePoint(0x2066)}.md`,
    }
    withResolver(fake({ state: 'current', at: hostile }), <CodeRefLink codeRef={hostile} full />)
    expect(document.querySelector('img')).toBeNull()
    expect(screen.getByRole('link').textContent).toContain(
      'docs/<img src=x onerror=alert(1)>⟨U+2066⟩.md',
    )
  })
})

// ------------------------------------------------------------------ the workspace's resolver, on the mocks

const changedPath = diffMockFile(0).changed.path
const changed = new Set(Array.from({ length: 40 }, (_, i) => diffMockFile(i).changed.path))

function Harness({ actions, children }: { actions: WorkspaceRefActions; children: ReactNode }) {
  const { resolver, notice, dismiss } = useWorkspaceRefResolver({
    pr: DIFF_MOCK_PR,
    head: HEAD,
    mergeBase: DIFF_MOCK_BASE,
    changed,
    actions,
  })
  const value = useMemo(() => resolver, [resolver])
  return (
    <CodeRefResolverContext.Provider value={value}>
      {children}
      {notice && (
        <RefNotice
          notice={notice}
          onDismiss={dismiss}
          onOpenCode={(href) => actions.openCodeScreen(href, false, false)}
        />
      )}
    </CodeRefResolverContext.Provider>
  )
}

function inWorkspace(node: ReactNode) {
  const actions = { reveal: vi.fn(), openFile: vi.fn(), openCodeScreen: vi.fn() }
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  render(
    <QueryClientProvider client={client}>
      <Harness actions={actions}>{node}</Harness>
    </QueryClientProvider>,
  )
  return actions
}

describe('the workspace resolver', () => {
  it('reveals lines of a changed file in the diff', async () => {
    const added = diffMockFile(0)
      .diff.hunks.flatMap((h) => h.lines)
      .find((l) => l.kind === 'ADDED')!.headLine!
    const at = ref({ path: changedPath, lines: { start: added, end: added } })
    const actions = inWorkspace(<CodeRefLink codeRef={at} zone="finding:k:0" />)
    fireEvent.click(screen.getByRole('link'))
    await waitFor(() => expect(actions.reveal).toHaveBeenCalledWith(at, 'finding:k:0'))
    expect(actions.openFile).not.toHaveBeenCalled()
    expect(screen.queryByRole('status')).toBeNull()
  })

  it('opens an unchanged file in the centre pane, and offers the code screen', async () => {
    const at = ref({
      path: 'common/src/main/java/io/netspring/common/util/OrgIds.java',
      lines: { start: 20, end: 20 },
    })
    const actions = inWorkspace(<CodeRefLink codeRef={at} />)
    fireEvent.click(screen.getByRole('link'))
    await waitFor(() => expect(actions.openFile).toHaveBeenCalledWith(at, false))
    const notice = await screen.findByRole('status')
    expect(notice).toHaveTextContent('Not changed in this PR')
    expect(screen.getByRole('link', { name: 'Open in code screen' })).toHaveAttribute(
      'href',
      `/code/${HEAD}/common/src/main/java/io/netspring/common/util/OrgIds.java?base=${DIFF_MOCK_BASE}#L20`,
    )
  })

  it('opens a base-side line of an unchanged file in the code screen at the merge-base', async () => {
    const at = ref({
      commit: DIFF_MOCK_BASE,
      side: 'BASE',
      path: 'x/Unchanged.java',
      lines: { start: 4, end: 4 },
    })
    const actions = inWorkspace(<CodeRefLink codeRef={at} />)
    fireEvent.click(screen.getByRole('link'))
    await waitFor(() =>
      expect(actions.openCodeScreen).toHaveBeenCalledWith(
        `/code/${DIFF_MOCK_BASE}/x/Unchanged.java#L4`,
        false,
        false,
      ),
    )
  })

  it('carries a moved ref to its lines at the head, says so on the link and after opening', async () => {
    const moved = ANNOTATION_MOCK_ITEMS.flatMap((a) => a.targets).find(
      (t) => t.resolved.state === 'MOVED' && t.ref.path && !t.ref.symbol,
    )!
    const old = parseCodeRef(moved.ref.text)!
    expect(old.commit).toBe(ANNOTATION_OLD_HEAD)
    const actions = inWorkspace(<CodeRefLink codeRef={old} />)
    const link = await screen.findByRole('link', { name: /\(moved\)$/ })
    fireEvent.click(link)
    await waitFor(() =>
      expect(actions.reveal).toHaveBeenCalledWith(parseCodeRef(moved.resolved.at!.text), undefined),
    )
    expect(await screen.findByRole('status')).toHaveTextContent(
      `Moved from :${old.lines!.start} at c0ffee0`,
    )
  })

  it('opens a symbol-only ref at its declaration through /symbol', async () => {
    const symbol = ref({ symbol: FLOW.guard })
    const actions = inWorkspace(<CodeRefLink codeRef={symbol} />)
    fireEvent.click(screen.getByRole('link', { name: 'OrgGuard.require(OrgId, Experiment)' }))
    await waitFor(() =>
      expect(actions.openFile).toHaveBeenCalledWith(
        ref({
          symbol: FLOW.guard,
          path: 'common/src/main/java/io/netspring/common/util/OrgIds.java',
          lines: { start: 20, end: 34 },
        }),
        false,
      ),
    )
  })

  it('turns a symbol the index does not know into text with the reason', async () => {
    const symbol = ref({ symbol: 'io.x.Nowhere#gone()' })
    const actions = inWorkspace(<CodeRefLink codeRef={symbol} />)
    fireEvent.click(screen.getByRole('link'))
    expect(
      await screen.findByLabelText('Nowhere.gone(), The index has no declaration of this symbol'),
    ).toBeInTheDocument()
    expect(screen.queryByRole('link', { name: /Nowhere/ })).toBeNull()
    expect(actions.reveal).not.toHaveBeenCalled()
    expect(actions.openFile).not.toHaveBeenCalled()
  })

  it('opens the code screen in a new tab on ⌘-click, wherever the place is', async () => {
    const at = ref({ path: changedPath, lines: { start: 3, end: 3 } })
    const actions = inWorkspace(<CodeRefLink codeRef={at} />)
    fireEvent.click(screen.getByRole('link'), { metaKey: true })
    await waitFor(() =>
      expect(actions.openCodeScreen).toHaveBeenCalledWith(
        `/code/${HEAD}/${changedPath.split('/').map(encodeURIComponent).join('/')}?base=${DIFF_MOCK_BASE}#L3`,
        true,
        false,
      ),
    )
    expect(actions.reveal).not.toHaveBeenCalled()
  })
})
