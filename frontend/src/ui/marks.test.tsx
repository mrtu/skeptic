import { render, screen } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import { authorshipOf, EditedMark, HumanMark, OriginMark, SkepticMark } from './SkepticMark'

describe('authorship', () => {
  it.each([
    ['FILE', false, 'agent'],
    ['SUBMISSION', false, 'agent'],
    ['AGENT', false, 'agent'],
    ['FILE', true, 'agent-edited'],
    ['SUBMISSION', true, 'agent-edited'],
    ['EDITED', false, 'agent-edited'],
    ['HUMAN', false, 'human'],
    // The user's own text is never the agent's, edited or not
    ['HUMAN', true, 'human'],
  ] as const)('%s, edited %s, is %s', (origin, edited, expected) => {
    expect(authorshipOf(origin, edited)).toBe(expected)
  })
})

describe('marks', () => {
  it('the Skeptic mark is an image named for the agent, drawn inline', () => {
    const { container } = render(<SkepticMark />)
    const mark = screen.getByRole('img', { name: 'Written by the agent' })
    expect(mark).toHaveClass('sk-mark-agent')
    // Inline SVG from React: no image request, no data URI
    expect(container.querySelector('svg')).not.toBeNull()
    expect(container.querySelector('img')).toBeNull()
    expect(container.innerHTML).not.toContain('data:')
  })

  it('names the job, model and date when known', () => {
    render(<SkepticMark detail={{ job: '01JOB', model: 'claude-opus-4', date: '10 Dec 2026' }} />)
    expect(
      screen.getByRole('img', {
        name: 'Written by the agent (job 01JOB, claude-opus-4, 10 Dec 2026)',
      }),
    ).toBeInTheDocument()
  })

  it('the human and edited marks', () => {
    render(
      <>
        <HumanMark />
        <EditedMark />
      </>,
    )
    expect(screen.getByRole('img', { name: 'Written by you' })).toHaveClass('sk-mark-human')
    expect(screen.getByRole('img', { name: 'Written by the agent, edited by you' })).toHaveClass(
      'sk-mark-agent-edited',
    )
  })

  it.each([
    ['FILE', false, 'Written by the agent'],
    ['SUBMISSION', true, 'Written by the agent, edited by you'],
    ['HUMAN', false, 'Written by you'],
  ] as const)('OriginMark for %s, edited %s', (origin, edited, name) => {
    render(<OriginMark origin={origin} edited={edited} />)
    expect(screen.getByRole('img', { name })).toBeInTheDocument()
  })

  it('is focusable for its tooltip unless told not to be', () => {
    const { rerender } = render(<SkepticMark />)
    expect(screen.getByRole('img')).toHaveAttribute('tabindex', '0')
    rerender(<SkepticMark tooltip={false} />)
    expect(screen.getByRole('img')).not.toHaveAttribute('tabindex')
  })
})
