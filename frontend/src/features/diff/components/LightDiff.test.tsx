import { fireEvent, render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import type { DiffLine, Hunk } from '../types'
import { placeZones } from '../model/zones'
import { LARGE_DIFF_LINES, LightDiff } from './LightDiff'

function hunkWithLongContext(): Hunk {
  const lines: DiffLine[] = []
  for (let n = 1; n <= 12; n++)
    lines.push({ kind: 'CONTEXT', baseLine: n, headLine: n, text: `line ${n}` })
  lines.push({ kind: 'REMOVED', baseLine: 13, text: 'old 13' })
  lines.push({ kind: 'ADDED', headLine: 13, text: 'new 13' })
  return { baseStart: 1, baseCount: 13, headStart: 1, headCount: 13, section: 'run()', lines }
}

const noZones = placeZones([], [])

describe('LightDiff', () => {
  it('collapses unchanged lines until asked to show them', () => {
    render(<LightDiff hunks={[hunkWithLongContext()]} zones={noZones} mode="unified" />)
    expect(screen.getByText('@@ -1,13 +1,13 @@ run()')).toBeInTheDocument()
    expect(screen.queryByText('line 1')).toBeNull()
    expect(screen.getByText('line 10')).toBeInTheDocument()

    fireEvent.click(screen.getByRole('button', { name: 'Show 9 unchanged lines' }))

    expect(screen.getByText('line 1')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /unchanged/ })).toBeNull()
  })

  it('shows markers and line numbers per side in unified view', () => {
    render(<LightDiff hunks={[hunkWithLongContext()]} zones={noZones} mode="unified" />)
    const removed = screen.getByText('old 13').closest('tr')!
    expect([...removed.querySelectorAll('td')].map((td) => td.textContent)).toEqual([
      '13',
      '',
      '-',
      'old 13',
    ])
    const added = screen.getByText('new 13').closest('tr')!
    expect([...added.querySelectorAll('td')].map((td) => td.textContent)).toEqual([
      '',
      '13',
      '+',
      'new 13',
    ])
  })

  it('puts the removed and added line side by side in split view', () => {
    render(<LightDiff hunks={[hunkWithLongContext()]} zones={noZones} mode="split" />)
    const row = screen.getByText('old 13').closest('tr')!
    expect([...row.querySelectorAll('td')].map((td) => td.textContent)).toEqual([
      '13',
      '-',
      'old 13',
      '13',
      '+',
      'new 13',
    ])
    expect(screen.getByRole('button', { name: 'Show 9 unchanged lines' })).toBeInTheDocument()
  })

  it('says how many lines are hidden before a hunk', () => {
    const hunk: Hunk = {
      baseStart: 41,
      baseCount: 1,
      headStart: 41,
      headCount: 1,
      lines: [{ kind: 'CONTEXT', baseLine: 41, headLine: 41, text: 'x' }],
    }
    render(<LightDiff hunks={[hunk]} zones={noZones} mode="unified" />)
    expect(screen.getByText('40 unchanged lines')).toBeInTheDocument()
  })
})

function hunkWithChanges(count: number): Hunk {
  const lines: DiffLine[] = []
  for (let n = 1; n <= count; n++) lines.push({ kind: 'ADDED', headLine: n, text: `added ${n}` })
  return { baseStart: 0, baseCount: 0, headStart: 1, headCount: count, lines }
}

describe('LightDiff over the line limit', () => {
  it('renders nothing past 3,000 changed lines by default', () => {
    expect(LARGE_DIFF_LINES).toBe(3000)
    const { container } = render(
      <LightDiff hunks={[hunkWithChanges(3001)]} zones={noZones} mode="unified" />,
    )
    expect(screen.getByText('Large diff not rendered')).toBeInTheDocument()
    expect(container.querySelectorAll('tr.light-diff-line')).toHaveLength(0)
  })

  it('renders a diff at the limit', () => {
    render(<LightDiff hunks={[hunkWithChanges(5)]} zones={noZones} mode="unified" lineLimit={5} />)
    expect(screen.queryByText('Large diff not rendered')).toBeNull()
    expect(screen.getByText('added 5')).toBeInTheDocument()
  })

  it('renders a large diff once asked to, in either layout', () => {
    const { container } = render(
      <LightDiff hunks={[hunkWithChanges(6)]} zones={noZones} mode="split" lineLimit={5} />,
    )
    expect(screen.queryByText('added 1')).toBeNull()
    expect(screen.getByText(/6 changed lines/)).toBeInTheDocument()

    fireEvent.click(screen.getByRole('button', { name: 'Load diff' }))

    expect(screen.queryByText('Large diff not rendered')).toBeNull()
    expect(container.querySelectorAll('tr.light-diff-line')).toHaveLength(6)
  })
})
