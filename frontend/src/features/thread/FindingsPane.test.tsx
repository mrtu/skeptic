// The Findings tab with threads (THR-6): each row's thread count and proposals dot, and the ways in and out of an
// opened finding: the thread mark, Enter on the selected row, `o`, the inline button, Escape and "All findings"
import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import { useState } from 'react'
import { describe, expect, it } from 'vitest'
import { STALE_FINDING_KEY, THREAD_FINDING_KEY } from '../../mocks/findings'
import { FindingsPane } from '../workspace/components/FindingsPane'
import { renderWithClient, useThreadServer, WithFindings } from './test-utils'

const PR = 18287
const { mock, configure } = useThreadServer()

function Pane() {
  const [selected, setSelected] = useState<string>()
  return (
    <WithFindings pr={PR}>
      {(findings) => (
        <FindingsPane
          pr={PR}
          findings={findings}
          findingsError={false}
          hints={[]}
          threads={[]}
          selectedKey={selected}
          onSelect={(key) => setSelected((was) => (was === key ? undefined : key))}
          onAnchor={() => {}}
          onHint={() => {}}
          onThread={() => {}}
          onOpenUnchanged={() => {}}
        />
      )}
    </WithFindings>
  )
}

function row(key: string) {
  return document.querySelector<HTMLElement>(`.finding-row[data-finding-key="${key}"]`)!
}

const detail = () => screen.queryByRole('region', { name: /^Finding 18287-/ })

function key(k: string, init: KeyboardEventInit = {}) {
  fireEvent.keyDown(document.activeElement ?? document.body, { key: k, ...init })
}

describe('the findings list with threads', () => {
  it('shows a thread count per finding, and a dot while proposals wait', async () => {
    renderWithClient(<Pane />)
    await screen.findByText('Missing org scope on save')
    const mark = within(row(THREAD_FINDING_KEY)).getByRole('button', {
      name: 'Open the thread: 3 messages, 1 proposal waiting',
    })
    expect(mark).toHaveTextContent('3')
    expect(mark).toHaveAttribute('data-proposals', 'true')
    expect(within(row(STALE_FINDING_KEY)).getByRole('button', { name: /2 messages/ })).toBeTruthy()
    // A finding with no thread has no mark
    expect(
      within(row('01JDABCDEF1234567890ABCDEFG')).queryByRole('button', { name: /thread/ }),
    ).toBeNull()
  })

  it('the count follows a reply: the mark loses its dot once the proposal is decided', async () => {
    const { client } = renderWithClient(<Pane />)
    await screen.findByText('Missing org scope on save')
    fireEvent.click(
      within(row(THREAD_FINDING_KEY)).getByRole('button', { name: /Open the thread/ }),
    )
    const card = await screen.findByRole('article', { name: /severity Warning → Nit/ })
    fireEvent.click(within(card).getByRole('button', { name: 'Accept' }))
    await screen.findByText(/^Accepted, pending export/)
    fireEvent.click(screen.getByRole('button', { name: 'All findings' }))
    await waitFor(() =>
      expect(
        within(row(THREAD_FINDING_KEY)).getByRole('button', { name: /Open the thread/ }),
      ).not.toHaveAttribute('data-proposals'),
    )
    expect(client).toBeTruthy()
    expect(mock().state.requests.at(-1)?.path).toMatch(/\/accept$/)
  })

  it('opens from the thread mark, and All findings goes back to the row', async () => {
    renderWithClient(<Pane />)
    await screen.findByText('Missing org scope on save')
    fireEvent.click(
      within(row(THREAD_FINDING_KEY)).getByRole('button', { name: /Open the thread/ }),
    )
    expect(await screen.findByRole('region', { name: 'Finding 18287-W3' })).toBeInTheDocument()
    expect(screen.getByRole('heading', { name: 'Missing org scope on save' })).toBeInTheDocument()
    await screen.findByRole('list', { name: 'Messages' })
    expect(document.activeElement).toHaveTextContent('All findings')
    fireEvent.click(screen.getByRole('button', { name: 'All findings' }))
    expect(detail()).toBeNull()
    await waitFor(() =>
      expect(document.activeElement).toBe(
        row(THREAD_FINDING_KEY).querySelector('.finding-row-button'),
      ),
    )
  })

  it('Enter on the selected row opens it, Escape goes back', async () => {
    renderWithClient(<Pane />)
    await screen.findByText('Missing org scope on save')
    const button = row(THREAD_FINDING_KEY).querySelector<HTMLElement>('.finding-row-button')!
    fireEvent.click(button)
    button.focus()
    fireEvent.keyDown(button, { key: 'Enter' })
    expect(await screen.findByRole('region', { name: 'Finding 18287-W3' })).toBeInTheDocument()
    key('Escape')
    await waitFor(() => expect(detail()).toBeNull())
  })

  it('o opens the selected finding, and the inline button does too', async () => {
    renderWithClient(<Pane />)
    await screen.findByText('Missing org scope on save')
    fireEvent.click(row(STALE_FINDING_KEY).querySelector('.finding-row-button')!)
    ;(document.activeElement as HTMLElement | null)?.blur()
    key('o')
    expect(await screen.findByRole('region', { name: 'Finding 18287-S1' })).toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: 'All findings' }))
    fireEvent.click(
      await screen.findByRole('button', { name: 'Open thread (2 messages, 1 proposal waiting)' }),
    )
    expect(await screen.findByRole('region', { name: 'Finding 18287-S1' })).toBeInTheDocument()
  })

  it('Escape in the reply box leaves it first, then goes back', async () => {
    renderWithClient(<Pane />)
    await screen.findByText('Missing org scope on save')
    fireEvent.click(
      within(row(THREAD_FINDING_KEY)).getByRole('button', { name: /Open the thread/ }),
    )
    const editor = await waitFor(() => {
      const found = document.querySelector<HTMLElement>(
        '.cm-content[aria-label="Message to the agent"]',
      )
      if (!found) throw new Error('no editor')
      return found
    })
    editor.focus()
    fireEvent.keyDown(editor, { key: 'Escape' })
    expect(detail()).not.toBeNull()
    expect(document.activeElement).toHaveTextContent('All findings')
    key('Escape')
    await waitFor(() => expect(detail()).toBeNull())
  })

  it('the composer and the proposal cards are reached with Tab', async () => {
    renderWithClient(<Pane />)
    await screen.findByText('Missing org scope on save')
    fireEvent.click(
      within(row(THREAD_FINDING_KEY)).getByRole('button', { name: /Open the thread/ }),
    )
    const card = await screen.findByRole('article', { name: /severity Warning → Nit/ })
    for (const control of [
      within(card).getByRole('button', { name: 'Accept' }),
      within(card).getByRole('button', { name: 'Reject…' }),
      screen.getByRole('button', { name: 'Preview' }),
      screen.getByRole('button', { name: 'Add context' }),
    ]) {
      expect(control.tabIndex).toBe(0)
      expect(control).not.toHaveAttribute('aria-hidden')
    }
    await waitFor(() =>
      expect(
        document.querySelector('.cm-content[aria-label="Message to the agent"]'),
      ).toHaveAttribute('contenteditable', 'true'),
    )
  })

  it('a reply that ends after "All findings" still updates the row: its count and its dot (T6-6)', async () => {
    configure({ running: true, runningReads: 1 })
    renderWithClient(<Pane />)
    await screen.findByText('Missing org scope on save')
    fireEvent.click(
      within(row(THREAD_FINDING_KEY)).getByRole('button', { name: /Open the thread/ }),
    )
    await screen.findByRole('listitem', { name: 'The agent is replying' })
    fireEvent.click(screen.getByRole('button', { name: 'All findings' }))
    expect(detail()).toBeNull()
    await waitFor(
      () =>
        expect(
          within(row(THREAD_FINDING_KEY)).getByRole('button', { name: /Open the thread/ }),
        ).toHaveAccessibleName('Open the thread: 4 messages, 2 proposals waiting'),
      { timeout: 4000 },
    )
  })
})
