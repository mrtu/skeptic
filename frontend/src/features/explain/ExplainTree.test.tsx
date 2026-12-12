import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { fireEvent, render as rtlRender, screen, within } from '@testing-library/react'
import type { ReactNode } from 'react'
import { describe, expect, it, vi } from 'vitest'
import { EXPLAIN_MOCK } from '../../mocks/explain'
import { FLOW } from '../../mocks/flow'
import { PLAN_STORIES } from '../../mocks/plan'
import { CodeRefResolverContext, type CodeRefResolver } from '../refs'
import { ExplainTree, type ExplainTreeProps } from './ExplainTree'
import { placeStageNotes } from './model'

/** With a query client: a symbol-only reference looks its declaration up. */
const render = (ui: ReactNode) =>
  rtlRender(<QueryClientProvider client={new QueryClient()}>{ui}</QueryClientProvider>)

const S1 = PLAN_STORIES[0]
const HEAD = EXPLAIN_MOCK.head

const resolver: CodeRefResolver = {
  resolve: (ref) => ({ state: 'current', at: ref }),
  lookup: async (ref) => ({ state: 'current', at: ref }),
  href: () => '/x',
  codeScreenHref: () => undefined,
  open: async (ref) => ({ state: 'current', at: ref }),
  eager: false,
}

function mount(props: Partial<ExplainTreeProps> = {}) {
  const onSelect = vi.fn()
  const notes = placeStageNotes(S1, EXPLAIN_MOCK.stories[0]).nodes
  render(
    <CodeRefResolverContext.Provider value={resolver}>
      <ExplainTree
        story={S1}
        head={HEAD}
        selected={0}
        onSelect={onSelect}
        annotations={new Map()}
        notes={notes}
        refs={EXPLAIN_MOCK.refs}
        stale={false}
        {...props}
      />
    </CodeRefResolverContext.Provider>,
  )
  return { onSelect }
}

const rows = () =>
  within(screen.getByRole('list', { name: /Call tree of/ }))
    .getAllByRole('listitem')
    .filter((li) => li.classList.contains('plan-tree-row'))

describe('the call tree in Explain', () => {
  it('is UI-8’s call tree with the agent’s notes on its rows, the fold and the wrapper one row each', () => {
    mount()
    const all = rows()
    expect(all).toHaveLength(S1.tree.length)
    expect(all[2]).toHaveTextContent('2 calls')
    expect(all[1]).toHaveTextContent('wraps 571')
    expect(all[1]).toHaveTextContent(/Wraps every GraphQL field/)
    // A note on the call into the guard sits on the guard's row, said to be on that call
    const guard = all[4]
    expect(within(guard).getByText(/calls it$/)).toBeInTheDocument()
    expect(guard.querySelector('[data-on="call"] [data-origin="agent"]')).not.toBeNull()
  })

  it('marks the node it is on, with or without a symbol', () => {
    mount({ selected: 2 })
    expect(rows()[2]).toHaveAttribute('aria-current', 'step')
    expect(rows()[0]).not.toHaveAttribute('aria-current')
  })

  it('selects a row on a click or Enter anywhere on it, the folded run too', () => {
    const { onSelect } = mount()
    fireEvent.click(rows()[2].querySelector('.plan-tree-node')!)
    expect(onSelect).toHaveBeenLastCalledWith(2)
    fireEvent.keyDown(rows()[2].querySelector('.plan-tree-node')!, { key: 'Enter' })
    expect(onSelect).toHaveBeenCalledTimes(2)
    // The row's own Flow button selects its symbol's node
    fireEvent.click(within(rows()[3]).getByRole('button', { name: /Show .* in the Flow view/ }))
    expect(onSelect).toHaveBeenLastCalledWith(S1.tree.find((n) => n.symbol === FLOW.save)!.index)
  })

  it('dims the notes of an explanation that is out of date', () => {
    mount({ stale: true })
    expect(rows()[1].querySelector('.explain-aside')).toHaveAttribute('data-stale', 'true')
  })
})

describe('when the call tree’s rows do not match', () => {
  it('lists the notes under the tree rather than losing them', async () => {
    vi.resetModules()
    vi.doMock('../plan/CallTree', () => ({
      CallTree: () => (
        <ol className="plan-tree" aria-label="Call tree of a changed markup">
          <li className="plan-tree-row">one row only</li>
        </ol>
      ),
    }))
    const { ExplainTree: Tree } = await import('./ExplainTree')
    const { placeStageNotes: place } = await import('./model')
    render(
      <CodeRefResolverContext.Provider value={resolver}>
        <Tree
          story={S1}
          head={HEAD}
          selected={0}
          onSelect={() => {}}
          annotations={new Map()}
          notes={place(S1, EXPLAIN_MOCK.stories[0]).nodes}
          refs={EXPLAIN_MOCK.refs}
          stale={false}
        />
      </CodeRefResolverContext.Provider>,
    )
    const fallback = await screen.findByRole('list', { name: 'Notes on the tree' })
    expect(fallback).toHaveTextContent(/Now takes an OrgId/)
    vi.doUnmock('../plan/CallTree')
  })
})
