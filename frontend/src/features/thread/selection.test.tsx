// State that must not outlive its finding (wave THR review, T6-1, T6-3, T7-1): the opened finding follows the
// selection (`n`, `p`, a zone in the diff), and a draft, an edit form, a void reason or the rollback dialog typed or
// opened for one finding never acts on the next. Drafts are kept per finding, across tabs and Escape
import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import { useState } from 'react'
import { describe, expect, it } from 'vitest'
import { STALE_FINDING_KEY, THREAD_FINDING_KEY } from '../../mocks/findings'
import { FindingsPane } from '../workspace/components/FindingsPane'
import { pasteInto, renderWithClient, useThreadServer, WithFindings } from './test-utils'

const PR = 18287
const { mock } = useThreadServer()

/** The Findings tab, with a way to move the selection as `n` or a click in the diff does, the detail open. */
function Pane() {
  const [selected, setSelected] = useState<string>(THREAD_FINDING_KEY)
  return (
    <>
      <button type="button" onClick={() => setSelected(STALE_FINDING_KEY)}>
        Select B
      </button>
      <button type="button" onClick={() => setSelected(THREAD_FINDING_KEY)}>
        Select A
      </button>
      <WithFindings pr={PR}>
        {(findings) => (
          <FindingsPane
            pr={PR}
            findings={findings}
            findingsError={false}
            hints={[]}
            threads={[]}
            selectedKey={selected}
            onSelect={setSelected}
            onAnchor={() => {}}
            onHint={() => {}}
            onThread={() => {}}
            onOpenUnchanged={() => {}}
          />
        )}
      </WithFindings>
    </>
  )
}

const editor = () =>
  document.querySelector<HTMLElement>('.cm-content[aria-label="Message to the agent"]')
const detailOf = (key: string) =>
  waitFor(() => {
    const found = document.querySelector<HTMLElement>(`.thr-detail[data-finding-key="${key}"]`)
    if (!found) throw new Error(`No detail of ${key}`)
    return found
  })

async function openA() {
  renderWithClient(<Pane />)
  await screen.findByText('Missing org scope on save')
  fireEvent.click(screen.getByRole('button', { name: /^Open thread/ }))
  await detailOf(THREAD_FINDING_KEY)
  await screen.findByRole('list', { name: 'Messages' })
}

async function select(which: 'A' | 'B') {
  fireEvent.click(screen.getByRole('button', { name: `Select ${which}` }))
  await detailOf(which === 'A' ? THREAD_FINDING_KEY : STALE_FINDING_KEY)
  await screen.findByRole('list', { name: 'Messages' })
}

const posts = () => mock().state.requests.filter((r) => r.path.endsWith('/thread/messages'))

describe('the opened finding follows the selection', () => {
  it("never carries a draft to another finding, and Send there posts only that finding's text", async () => {
    await openA()
    await pasteInto('Message to the agent', 'Only about finding A')
    expect(editor()).toHaveTextContent('Only about finding A')

    await select('B')
    await waitFor(() => expect(editor()).not.toHaveTextContent('Only about finding A'))
    // Nothing to send on B: its box is empty, so ⌘Enter does nothing
    expect(screen.getByRole('button', { name: 'Send' })).toBeDisabled()
    fireEvent.keyDown(editor()!, { key: 'Enter', metaKey: true })
    expect(posts()).toHaveLength(0)

    await pasteInto('Message to the agent', 'About B')
    fireEvent.click(screen.getByRole('button', { name: 'Send' }))
    await waitFor(() => expect(posts()).toHaveLength(1))
    expect(posts()[0]).toMatchObject({
      path: `/api/findings/${STALE_FINDING_KEY}/thread/messages`,
      body: { text: 'About B', ask: true },
    })

    // A's draft waited for it
    await select('A')
    await waitFor(() => expect(editor()).toHaveTextContent('Only about finding A'))
  })

  it('never carries an open void form and its reason to another finding', async () => {
    await openA()
    const a = await detailOf(THREAD_FINDING_KEY)
    fireEvent.click(within(a).getByText('Finding text, anchors and edits'))
    fireEvent.click(within(a).getByRole('button', { name: 'Void' }))
    fireEvent.change(within(a).getByLabelText('Reason for voiding'), {
      target: { value: 'A is not real' },
    })

    await select('B')
    const b = await detailOf(STALE_FINDING_KEY)
    expect(within(b).queryByLabelText('Reason for voiding')).toBeNull()
    expect(within(b).queryByRole('button', { name: 'Confirm void' })).toBeNull()
    expect(mock().state.requests.filter((r) => r.method === 'PATCH')).toHaveLength(0)
  })

  it('never carries an open edit form to another finding', async () => {
    await openA()
    const a = await detailOf(THREAD_FINDING_KEY)
    fireEvent.click(within(a).getByText('Finding text, anchors and edits'))
    fireEvent.click(within(a).getByRole('button', { name: 'Edit' }))
    expect(within(a).getByRole('form', { name: 'Edit finding text' })).toBeInTheDocument()

    await select('B')
    const b = await detailOf(STALE_FINDING_KEY)
    expect(within(b).queryByRole('form', { name: 'Edit finding text' })).toBeNull()
  })

  it("starts B on its thread, not on A's tab", async () => {
    await openA()
    fireEvent.click(screen.getByRole('tab', { name: /Proposals/ }))
    expect(screen.getByRole('tab', { name: /Proposals/ })).toHaveAttribute('aria-selected', 'true')
    fireEvent.click(screen.getByRole('button', { name: 'Select B' }))
    await detailOf(STALE_FINDING_KEY)
    expect(screen.getByRole('tab', { name: /Thread/ })).toHaveAttribute('aria-selected', 'true')
  })
})

describe('a draft is kept per finding (T6-3)', () => {
  it('survives the Proposals and Timeline tabs', async () => {
    await openA()
    await pasteInto('Message to the agent', 'A long message')
    fireEvent.click(screen.getByRole('tab', { name: /Timeline/ }))
    await waitFor(() => expect(editor()).toBeNull())
    fireEvent.click(screen.getByRole('tab', { name: /Thread/ }))
    await waitFor(() => expect(editor()).toHaveTextContent('A long message'))
  })

  it('survives "All findings" and opening the finding again', async () => {
    await openA()
    await pasteInto('Message to the agent', 'Kept while I look around')
    fireEvent.click(screen.getByRole('button', { name: 'All findings' }))
    await waitFor(() => expect(editor()).toBeNull())
    fireEvent.click(screen.getByRole('button', { name: /^Open thread/ }))
    await screen.findByRole('list', { name: 'Messages' })
    await waitFor(() => expect(editor()).toHaveTextContent('Kept while I look around'))
  })

  it('is forgotten once sent, and so is its context', async () => {
    await openA()
    await pasteInto('Message to the agent', 'Sent once')
    fireEvent.click(screen.getByRole('button', { name: 'Add context' }))
    fireEvent.change(screen.getByLabelText(/^Attached context/), { target: { value: 'a log' } })
    fireEvent.click(screen.getByRole('button', { name: 'Note' }))
    await waitFor(() => expect(posts()).toHaveLength(1))
    await waitFor(() => expect(editor()).not.toHaveTextContent('Sent once'))
    expect(screen.queryByLabelText(/^Attached context/)).toBeNull()
    fireEvent.click(screen.getByRole('button', { name: 'All findings' }))
    fireEvent.click(screen.getByRole('button', { name: /^Open thread/ }))
    await screen.findByRole('list', { name: 'Messages' })
    expect(editor()).not.toHaveTextContent('Sent once')
  })
})
