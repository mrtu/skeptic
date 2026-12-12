import { fireEvent, render, screen, within } from '@testing-library/react'
import { describe, expect, it, vi } from 'vitest'
import {
  ANNOTATION_ANALYSING_PR,
  ANNOTATION_MOCK_ITEMS,
  ANNOTATION_MOCK_PR,
  annotationPage,
} from '../../mocks/annotations'
import { DEFAULT_FILTER, formatFilter, parseFilter } from './filter'
import { AnnotationFilterControl, AnnotationStatus } from './FilterControl'

const url = new URL('http://localhost/')
const full = annotationPage(ANNOTATION_MOCK_PR, url)
const analysing = annotationPage(ANNOTATION_ANALYSING_PR, url)

function row(kind: string) {
  return document.querySelector<HTMLElement>(`tr[data-kind="${kind}"]`)!
}

describe('the annotation filter', () => {
  it('lists each kind the diff shows with its count and where it shows (Q7)', () => {
    render(<AnnotationFilterControl page={full} filter={DEFAULT_FILTER} onChange={() => {}} />)
    const signals = ANNOTATION_MOCK_ITEMS.filter((a) => a.kind === 'signal').length
    expect(within(row('signal')).getByText(String(signals))).toBeInTheDocument()
    expect(within(row('signal')).getByRole('button', { name: 'Gutter' })).toHaveAttribute(
      'aria-pressed',
      'true',
    )
    expect(within(row('finding')).getByRole('button', { name: 'Zone' })).toHaveAttribute(
      'aria-pressed',
      'true',
    )
    expect(within(row('proposal-evidence')).getByRole('button', { name: 'Off' })).toHaveAttribute(
      'aria-pressed',
      'true',
    )
    // A flow step has no zone to offer, and story nodes are drawn by the Flow view only
    expect(within(row('flow-step')).queryByRole('button', { name: 'Zone' })).toBeNull()
    expect(document.querySelector('tr[data-kind="story-node"]')).toBeNull()
  })

  it('changes a kind’s surface and a source, and resets to the defaults', () => {
    const onChange = vi.fn()
    const { rerender } = render(
      <AnnotationFilterControl page={full} filter={DEFAULT_FILTER} onChange={onChange} />,
    )
    expect(screen.getByRole('button', { name: 'Reset to defaults' })).toBeDisabled()
    fireEvent.click(within(row('signal')).getByRole('button', { name: 'Zone' }))
    expect(formatFilter(onChange.mock.lastCall![0])).toBe('signal:zone')
    fireEvent.click(
      within(screen.getByRole('group', { name: 'Sources' })).getByRole('button', {
        name: /GitHub/,
      }),
    )
    expect(formatFilter(onChange.mock.lastCall![0])).toBe('-GITHUB')

    rerender(
      <AnnotationFilterControl
        page={full}
        filter={parseFilter('signal:zone,-GITHUB')}
        onChange={onChange}
      />,
    )
    expect(screen.getByText('2 changed')).toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: 'Reset to defaults' }))
    expect(onChange.mock.lastCall![0]).toEqual(DEFAULT_FILTER)
  })

  it('says a kind whose source is off or has not run plainly, never "none"', () => {
    render(<AnnotationFilterControl page={analysing} filter={DEFAULT_FILTER} onChange={() => {}} />)
    expect(within(row('signal')).getByText('not run at this head')).toBeInTheDocument()
    expect(within(row('overlay-note')).getByText('off')).toBeInTheDocument()
    expect(within(row('signal')).queryByText('none')).toBeNull()
    expect(within(row('finding')).queryByText('none')).toBeNull()
    // Threads answered and sent two: a count
    expect(within(row('github-thread')).getByText('2')).toBeInTheDocument()
    expect(
      within(screen.getByRole('list', { name: 'Not loaded at this head' })).getAllByRole('listitem')
        .length,
    ).toBe(analysing.sources.filter((s) => s.state !== 'OK').length)
  })
})

describe('the batch status', () => {
  it('says each state once, naming the providers in it, with each one’s detail in its title', () => {
    render(<AnnotationStatus page={analysing} failed={false} />)
    const status = screen.getByRole('status')
    const lines = [...status.querySelectorAll('.ann-status-line')]
    expect(lines.map((l) => l.textContent)).toEqual([
      'Not run at this head: Findings, Hints, Graph notes, Plan, Explanation. Their kinds are not shown, which does not mean there are none.',
      'Off: Overlay. Their kinds are not shown, which does not mean there are none.',
    ])
    expect(lines[0]!.getAttribute('title')).toContain(
      'Plan: not run at this head (no signals, story nodes, impacted points shown). No plan at this head yet',
    )
  })

  it('says a failed provider and a page that could not load', () => {
    const failed = {
      ...full,
      sources: [
        {
          source: 'hints',
          kinds: ['hint' as const],
          state: 'FAILED' as const,
          detail: 'bad <b>db</b>',
        },
      ],
    }
    const { unmount } = render(<AnnotationStatus page={failed} failed={false} />)
    expect(screen.getByRole('status')).toHaveTextContent('Failed to load: Hints.')
    expect(screen.getByRole('status').querySelector('[data-state="FAILED"]')).toHaveAttribute(
      'title',
      'Hints: failed to load (no hints shown). bad <b>db</b>',
    )
    expect(document.querySelector('b')).toBeNull()
    unmount()
    render(<AnnotationStatus page={undefined} failed />)
    expect(screen.getByRole('status')).toHaveTextContent('Could not load the annotations')
  })

  it('says nothing when every provider answered', () => {
    const { container } = render(<AnnotationStatus page={full} failed={false} />)
    expect(container).toBeEmptyDOMElement()
  })
})
