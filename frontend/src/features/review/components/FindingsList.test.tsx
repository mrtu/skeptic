import { fireEvent, render, screen } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import type { components } from '../../../api/schema'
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

describe('FindingsList', () => {
  it('keeps the id, the status and the origin apart (first look, 2026-12-10)', () => {
    const onSelect = vi.fn()
    render(<FindingsList findings={[finding]} onSelectFinding={onSelect} />)
    const item = screen.getByRole('listitem')
    // Not "OPEN18315-W1FILE" run together
    expect(item.textContent).not.toMatch(/OPEN18315|W1FILE|W1OPEN/)
    expect(item).toHaveTextContent('18315-W1 · open · from the review file')
    fireEvent.click(item)
    expect(onSelect).toHaveBeenCalledWith(finding.key)
  })

  it('says each status and origin in words', () => {
    render(
      <FindingsList
        findings={[
          { ...finding, key: 'a', fileId: undefined, status: 'NOT_RELEVANT', origin: 'HUMAN' },
          { ...finding, key: 'b', fileId: '18315-W2', status: 'DRAFT', origin: 'SUBMISSION' },
        ]}
        onSelectFinding={vi.fn()}
      />,
    )
    const [human, draft] = screen.getAllByRole('listitem')
    expect(human).toHaveTextContent('not relevant · added by hand')
    expect(draft).toHaveTextContent('18315-W2 · draft · submitted by the agent')
  })
})
