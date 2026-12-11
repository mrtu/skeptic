// The findings list every pane draws (UX §1.1), with a row slot for what a feature adds to each row (UX-13)
import { fireEvent, render, screen, within } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import type { components } from '../../api/schema'
import { FindingsList } from './FindingsList'

type Finding = components['schemas']['Finding']

const finding: Finding = {
  key: '01JDFND0000000000000000001',
  pr: 18315,
  fileId: '18315-W1',
  severity: 'WARNING',
  title: 'Missing org scope',
  origin: 'FILE',
  status: 'OPEN',
  anchors: [],
  flow: [],
  pendingEdits: [],
}

const edit = {
  id: '01JDEDT0000000000000000001',
  kind: 'severity' as const,
  payload: { severity: 'BLOCKER' as const, from: 'WARNING' as const },
  createdAt: '2026-12-10T10:00:00Z',
}

describe('FindingsList', () => {
  it('keeps the id, the title and the status apart (first look, 2026-12-10)', () => {
    const onSelect = vi.fn()
    render(<FindingsList findings={[finding]} onSelectFinding={onSelect} />)
    const item = screen.getByRole('listitem')
    expect(within(item).getByText('18315-W1')).toHaveClass('finding-row-id')
    expect(within(item).getByText('Missing org scope')).toHaveClass('finding-row-title')
    expect(within(item).getByText('open')).toHaveClass('finding-row-status')
    fireEvent.click(within(item).getByRole('button'))
    expect(onSelect).toHaveBeenCalledWith(finding.key)
  })

  it('groups by severity with a count per group', () => {
    render(
      <FindingsList
        findings={[
          { ...finding, key: 'n', severity: 'NIT', fileId: '18315-N1' },
          finding,
          { ...finding, key: 'b', severity: 'BLOCKER', fileId: '18315-B1' },
          { ...finding, key: 'w2', fileId: '18315-W2' },
        ]}
        onSelectFinding={vi.fn()}
      />,
    )
    const groups = screen.getAllByRole('region')
    expect(groups.map((g) => g.getAttribute('aria-label'))).toEqual([
      'Blockers',
      'Warnings',
      'Nits',
    ])
    expect(within(groups[1]).getByRole('heading')).toHaveTextContent('Warnings2')
  })

  it('marks who wrote each finding: the agent, the user, or the agent edited by the user (UX §1.5)', () => {
    render(
      <FindingsList
        findings={[
          { ...finding, key: 'a', fileId: '18315-W1', origin: 'FILE' },
          { ...finding, key: 'b', fileId: '18315-W2', origin: 'SUBMISSION', status: 'DRAFT' },
          { ...finding, key: 'c', fileId: undefined, origin: 'HUMAN', status: 'NOT_RELEVANT' },
          { ...finding, key: 'd', fileId: '18315-W3', origin: 'FILE', pendingEdits: [edit] },
        ]}
        onSelectFinding={vi.fn()}
      />,
    )
    const [file, submission, human, edited] = screen.getAllByRole('listitem')
    expect(within(file).getByRole('img', { name: 'Written by the agent' })).toBeTruthy()
    expect(file).toHaveTextContent('from the review file')
    expect(within(submission).getByRole('img', { name: 'Written by the agent' })).toBeTruthy()
    expect(submission).toHaveTextContent('draft')
    expect(submission).toHaveTextContent('submitted by the agent')
    expect(within(human).getByRole('img', { name: 'Written by you' })).toBeTruthy()
    expect(human).toHaveTextContent('not relevant')
    expect(human).toHaveTextContent('added by hand')
    expect(
      within(edited).getByRole('img', { name: 'Written by the agent, edited by you' }),
    ).toBeTruthy()
    expect(within(edited).queryByRole('img', { name: 'Written by the agent' })).toBeNull()
  })

  it('shows the detail of the selected finding under it', () => {
    render(
      <FindingsList
        findings={[finding, { ...finding, key: 'other', fileId: '18315-W2' }]}
        selectedKey={finding.key}
        onSelectFinding={vi.fn()}
        renderDetail={(f) => <p>Detail of {f.fileId}</p>}
      />,
    )
    expect(screen.getByText('Detail of 18315-W1')).toBeInTheDocument()
    expect(screen.queryByText('Detail of 18315-W2')).toBeNull()
    const [selected] = screen.getAllByRole('button')
    expect(selected).toHaveAttribute('aria-expanded', 'true')
  })

  it('keeps hostile titles as text, with bidi controls shown', () => {
    render(
      <FindingsList
        findings={[{ ...finding, title: '<img src=x onerror=alert(1)> safe‮gnp.exe' }]}
        onSelectFinding={vi.fn()}
      />,
    )
    const title = screen.getByText(/onerror/)
    expect(title.textContent).toBe('<img src=x onerror=alert(1)> safe⟨U+202E⟩gnp.exe')
    expect(document.querySelector('img[src="x"]')).toBeNull()
  })

  it('draws what the row slot gives each row, after its button and before its mark', () => {
    render(
      <FindingsList
        findings={[finding, { ...finding, key: 'other', fileId: '18315-W2' }]}
        onSelectFinding={vi.fn()}
        renderRowEnd={(f) =>
          f.key === 'other' ? null : <span data-testid="extra">Extra for {f.fileId}</span>
        }
      />,
    )
    const [first, second] = screen.getAllByRole('listitem')
    const extra = within(first).getByTestId('extra')
    expect(extra).toHaveTextContent('Extra for 18315-W1')
    expect(extra.previousElementSibling).toHaveClass('finding-row-button')
    const mark = within(first).getByRole('img', { name: 'Written by the agent' })
    expect(extra.compareDocumentPosition(mark) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy()
    expect(within(second).queryByTestId('extra')).toBeNull()
  })

  it('opens the selected row on Enter, and only the selected one', () => {
    const onOpen = vi.fn()
    const onSelect = vi.fn()
    render(
      <FindingsList
        findings={[finding, { ...finding, key: 'other', fileId: '18315-W2' }]}
        selectedKey={finding.key}
        onSelectFinding={onSelect}
        onOpenFinding={onOpen}
      />,
    )
    const [selected, other] = screen.getAllByRole('button')
    fireEvent.keyDown(other, { key: 'Enter' })
    expect(onOpen).not.toHaveBeenCalled()
    // Cmd or Ctrl and Enter belong to the shortcuts
    fireEvent.keyDown(selected, { key: 'Enter', metaKey: true })
    expect(onOpen).not.toHaveBeenCalled()
    fireEvent.keyDown(selected, { key: 'Enter' })
    expect(onOpen).toHaveBeenCalledWith(finding.key)
    expect(onSelect).not.toHaveBeenCalled()
  })

  it('leaves Enter to the button without onOpenFinding', () => {
    render(
      <FindingsList findings={[finding]} selectedKey={finding.key} onSelectFinding={vi.fn()} />,
    )
    const event = new KeyboardEvent('keydown', { key: 'Enter', bubbles: true, cancelable: true })
    screen.getByRole('button').dispatchEvent(event)
    expect(event.defaultPrevented).toBe(false)
  })
})
