import { act, fireEvent, render, screen, within } from '@testing-library/react'
import { StrictMode, useState } from 'react'
import { describe, expect, it, vi } from 'vitest'
import {
  Badge,
  Button,
  CountChips,
  describeCounts,
  Dialog,
  EmptyState,
  ExternalLink,
  FreshnessBadge,
  Icon,
  IconButton,
  JobStatusBadge,
  Kbd,
  RelativeTime,
  SeverityBadge,
  Sha,
  SplitButton,
  Tabs,
  Tooltip,
  VerdictBadge,
} from '.'
import { formatRelative } from './RelativeTime'

/** Keyboard focus, as a Tab would give: Radix opens a tooltip on focus at once. */
function focus(element: Element) {
  act(() => {
    ;(element as HTMLElement).focus()
  })
}

function pressEscape() {
  fireEvent.keyDown(document.activeElement ?? document.body, { key: 'Escape' })
}

/** The element that is focusable for keyboard users, first in the document. */
function firstFocusable(): HTMLElement {
  const element = document.body.querySelector<HTMLElement>('button, a[href], [tabindex="0"]')
  if (!element) throw new Error('Nothing focusable')
  return element
}

describe('Icon', () => {
  it('is hidden from assistive technology unless labelled', () => {
    const { container } = render(<Icon name="check" />)
    expect(container.querySelector('svg')).toHaveAttribute('aria-hidden', 'true')
  })

  it('is an image with its label', () => {
    render(<Icon name="check" label="Approved" />)
    expect(screen.getByRole('img', { name: 'Approved' })).toBeInTheDocument()
  })
})

describe('Tooltip', () => {
  it('opens on keyboard focus at once and closes on Escape', async () => {
    render(
      <Tooltip content="The full SHA">
        <button type="button">abc1234</button>
      </Tooltip>,
    )
    focus(firstFocusable())
    expect(screen.getByRole('button', { name: 'abc1234' })).toHaveFocus()
    expect(await screen.findByRole('tooltip')).toHaveTextContent('The full SHA')
    pressEscape()
    expect(screen.queryByRole('tooltip')).not.toBeInTheDocument()
  })

  it('renders untrusted text as text', async () => {
    render(
      <Tooltip content={'<img src=x onerror="window.__tip=1">'}>
        <button type="button">x</button>
      </Tooltip>,
    )
    focus(firstFocusable())
    const tip = await screen.findByRole('tooltip')
    expect(tip).toHaveTextContent('<img src=x onerror="window.__tip=1">')
    expect(document.querySelector('img')).toBeNull()
  })
})

describe('Button and IconButton', () => {
  it('a button is type="button" by default', () => {
    render(<Button>Review</Button>)
    expect(screen.getByRole('button', { name: 'Review' })).toHaveAttribute('type', 'button')
  })

  it('an icon button is named by its label, which is also its tooltip', async () => {
    const onClick = vi.fn()
    render(<IconButton icon="sync" label="Sync now" onClick={onClick} />)
    const button = screen.getByRole('button', { name: 'Sync now' })
    focus(firstFocusable())
    expect(button).toHaveFocus()
    expect(await screen.findByRole('tooltip')).toHaveTextContent('Sync now')
    fireEvent.click(button)
    expect(onClick).toHaveBeenCalledOnce()
  })

  it('an icon button without a label does not type-check', () => {
    // @ts-expect-error label is required: an icon-only control needs a name and a tooltip
    const element = <IconButton icon="sync" />
    expect(element).toBeTruthy()
  })
})

describe('badges', () => {
  it('a badge with a tooltip is focusable and says what it means', async () => {
    render(
      <Badge tone="success" glyph="dot" tooltip="Reviewed at the current head">
        Current
      </Badge>,
    )
    focus(firstFocusable())
    expect(screen.getByText('Current').closest('.sk-badge')).toHaveFocus()
    expect(await screen.findByRole('tooltip')).toHaveTextContent('Reviewed at the current head')
  })

  it.each([
    ['none', 'Not reviewed', 'sk-tone-neutral'],
    ['current', 'Current', 'sk-tone-success'],
    ['stale', 'Stale', 'sk-tone-attention'],
    ['rebased', 'Rebased', 'sk-tone-accent'],
    ['unknown', 'Unknown', 'sk-tone-neutral'],
  ] as const)('freshness %s reads %s', (freshness, label, tone) => {
    render(<FreshnessBadge freshness={freshness} />)
    expect(screen.getByText(label).closest('.sk-badge')).toHaveClass(tone)
  })

  it('stale counts new commits, running shows its numbers', () => {
    const { rerender } = render(<FreshnessBadge freshness="stale" newCommits={3} />)
    expect(screen.getByText('3 new commits')).toBeInTheDocument()
    rerender(<FreshnessBadge freshness="stale" running={{ turns: 12, costUsd: 1.2 }} />)
    expect(screen.getByText('12 turns · $1.20')).toBeInTheDocument()
    expect(document.querySelector('.sk-badge-ring')).not.toBeNull()
  })

  it('verdicts have their label, and anything else its own text', () => {
    const { rerender } = render(<VerdictBadge kind="REQUEST_CHANGES" text="Request changes" />)
    expect(screen.getByText('Changes requested').closest('.sk-badge')).toHaveClass('sk-tone-danger')
    rerender(<VerdictBadge kind="OTHER" text="<b>Ship it</b>" at="a1b2c3d4e5" />)
    expect(screen.getByText('<b>Ship it</b>')).toBeInTheDocument()
    expect(screen.getByText('at a1b2c3d')).toBeInTheDocument()
  })

  it('cuts a long verdict of its own words to the badge, whole in the tooltip', async () => {
    const long = 'Approve once the org scope is fixed and the migration is split. '.repeat(10)
    render(<VerdictBadge kind="OTHER" text={long} />)
    expect(screen.getByText(long.trim())).toHaveClass('sk-badge-text')
    focus(firstFocusable())
    expect(await screen.findByRole('tooltip')).toHaveTextContent(`Verdict: ${long.trim()}`)
  })

  it('job statuses are coloured by outcome', () => {
    render(
      <>
        <JobStatusBadge status="SUCCEEDED" />
        <JobStatusBadge status="BUDGET_EXCEEDED" />
        <JobStatusBadge status="NEEDS_ATTENTION" />
      </>,
    )
    expect(screen.getByText('Succeeded').closest('.sk-badge')).toHaveClass('sk-tone-success')
    expect(screen.getByText('Budget exceeded').closest('.sk-badge')).toHaveClass('sk-tone-danger')
    expect(screen.getByText('Needs attention').closest('.sk-badge')).toHaveClass('sk-tone-severe')
  })

  it('severity badges', () => {
    render(<SeverityBadge severity="WARNING" />)
    expect(screen.getByText('Warning').closest('.sk-badge')).toHaveClass('sk-tone-attention')
  })

  it('count chips hide zeros and are named by their counts', () => {
    render(<CountChips counts={{ BLOCKER: 1, WARNING: 3, SUGGESTION: 0, NIT: 2 }} />)
    const chips = screen.getByRole('img', { name: '1 blocker, 3 warnings, 2 nits' })
    expect(within(chips).getByText('B1')).toHaveClass('sk-tone-danger')
    expect(within(chips).getByText('W3')).toBeInTheDocument()
    expect(within(chips).queryByText(/^S/)).not.toBeInTheDocument()
    expect(within(chips).getByText('N2')).toHaveClass('sk-tone-neutral')
  })

  it('count chips can show a total, and say when there are none', () => {
    const { rerender } = render(<CountChips counts={{ WARNING: 2, NIT: 1 }} total />)
    expect(screen.getByRole('img', { name: '2 warnings, 1 nit' })).toHaveTextContent('3')
    rerender(<CountChips counts={{}} />)
    expect(screen.getByRole('img', { name: 'No open findings' })).toBeInTheDocument()
    expect(describeCounts({ BLOCKER: 2 })).toBe('2 blockers')
  })
})

describe('ExternalLink', () => {
  it('opens https in a new tab without opener or referrer, with the URL in its tooltip', async () => {
    render(<ExternalLink href="https://github.com/o/r/pull/1">PR #1</ExternalLink>)
    const link = screen.getByRole('link', { name: 'PR #1' })
    expect(link).toHaveAttribute('href', 'https://github.com/o/r/pull/1')
    expect(link).toHaveAttribute('target', '_blank')
    expect(link).toHaveAttribute('rel', 'noopener noreferrer')
    focus(firstFocusable())
    expect(await screen.findByRole('tooltip')).toHaveTextContent('https://github.com/o/r/pull/1')
  })

  it.each([
    'javascript:alert(1)',
    'http://github.com/o/r',
    'data:text/html,<b>x</b>',
    '//evil.com',
    'not a url',
    'https://user:pass@github.com/',
  ])('refuses %s: text, no link', (href) => {
    render(<ExternalLink href={href}>somewhere</ExternalLink>)
    expect(screen.queryByRole('link')).not.toBeInTheDocument()
    expect(screen.getByText('somewhere')).toBeInTheDocument()
  })
})

describe('Sha', () => {
  const SHA = 'a1b2c3d4e5f60718293a4b5c6d7e8f9012345678'

  it('shows 7 characters with the full SHA in its tooltip', async () => {
    render(<Sha sha={SHA} />)
    expect(screen.getByLabelText(`Commit ${SHA}`)).toHaveTextContent('a1b2c3d')
    focus(firstFocusable())
    expect(await screen.findByRole('tooltip')).toHaveTextContent(SHA)
  })

  it('links to the commit on GitHub when the URL is known', () => {
    render(<Sha sha={SHA} githubUrl="https://github.com/netspringio/netspring" />)
    expect(screen.getByRole('link', { name: /a1b2c3d/ })).toHaveAttribute(
      'href',
      `https://github.com/netspringio/netspring/commit/${SHA}`,
    )
  })

  it('never links a short or malformed SHA', () => {
    render(<Sha sha="a1b2c3d" githubUrl="https://github.com/o/r" />)
    expect(screen.queryByRole('link')).not.toBeInTheDocument()
  })
})

describe('RelativeTime', () => {
  const now = new Date('2026-12-10T12:00:00Z')

  it.each([
    ['2026-12-10T11:59:30Z', 'just now'],
    ['2026-12-10T11:55:00Z', '5m ago'],
    ['2026-12-10T10:00:00Z', '2h ago'],
    ['2026-12-07T12:00:00Z', '3d ago'],
    ['2026-11-26T12:00:00Z', '2w ago'],
    ['2026-10-01T12:00:00Z', '1 Oct'],
    ['2025-10-01T12:00:00Z', '1 Oct 2025'],
  ])('%s reads %s', (at, text) => {
    expect(formatRelative(at, now)).toBe(text)
  })

  it('is a <time> with the absolute time in its tooltip', async () => {
    render(<RelativeTime date="2026-12-10T10:00:00Z" now={now} suffix={false} />)
    const time = screen.getByText('2h')
    expect(time.tagName).toBe('TIME')
    expect(time).toHaveAttribute('datetime', '2026-12-10T10:00:00.000Z')
    focus(firstFocusable())
    expect(await screen.findByRole('tooltip')).toHaveTextContent('2026')
  })
})

describe('SplitButton', () => {
  it('runs the primary action, and the others from its menu', async () => {
    const review = vi.fn()
    const carry = vi.fn()
    render(
      <SplitButton
        label="Re-review"
        onClick={review}
        menuLabel="More review actions"
        items={[
          { label: 'Carry forward', onSelect: carry, description: 'Rebase only, no AI' },
          { label: 'Review with options...', onSelect: vi.fn(), disabled: true },
        ]}
      />,
    )
    fireEvent.click(screen.getByRole('button', { name: 'Re-review' }))
    expect(review).toHaveBeenCalledOnce()
    fireEvent.keyDown(screen.getByRole('button', { name: 'More review actions' }), { key: 'Enter' })
    const menu = await screen.findByRole('menu')
    expect(within(menu).getByRole('menuitem', { name: /Review with options/ })).toHaveAttribute(
      'aria-disabled',
      'true',
    )
    fireEvent.click(within(menu).getByRole('menuitem', { name: /Carry forward/ }))
    expect(carry).toHaveBeenCalledOnce()
  })

  it('disables its menu with its action, so nothing starts twice (UX6-3)', () => {
    render(
      <SplitButton
        label="Review"
        onClick={vi.fn()}
        disabled
        items={[{ label: 'Review with options...', onSelect: vi.fn() }]}
      />,
    )
    expect(screen.getByRole('button', { name: 'Review' })).toBeDisabled()
    expect(screen.getByRole('button', { name: 'More actions' })).toBeDisabled()
  })
})

describe('Dialog', () => {
  function Harness({ onClose }: { onClose?: () => void }) {
    const [open, setOpen] = useState(true)
    return (
      <Dialog
        open={open}
        title="Review with options"
        onClose={() => {
          onClose?.()
          setOpen(false)
        }}
        footer={<Button>Start</Button>}
      >
        <p>Model and effort</p>
      </Dialog>
    )
  }

  it('is a modal named by its title, and closes from its close button', async () => {
    const onClose = vi.fn()
    render(<Harness onClose={onClose} />)
    const dialog = screen.getByRole('dialog', { name: 'Review with options' })
    expect(dialog).toHaveAttribute('open')
    expect(within(dialog).getByText('Model and effort')).toBeInTheDocument()
    fireEvent.click(within(dialog).getByRole('button', { name: 'Close' }))
    expect(onClose).toHaveBeenCalled()
    expect(screen.queryByText('Model and effort')).not.toBeInTheDocument()
  })

  it('closes on Escape', () => {
    const onClose = vi.fn()
    render(<Harness onClose={onClose} />)
    const dialog = screen.getByRole('dialog', { name: 'Review with options' })
    act(() => {
      dialog.dispatchEvent(new Event('cancel', { cancelable: true }))
    })
    expect(onClose).toHaveBeenCalled()
  })

  it('starts focus on its body, so no tooltip opens and the first Escape is the dialog’s (UX6-1)', async () => {
    render(<Harness />)
    const dialog = screen.getByRole('dialog', { name: 'Review with options' })
    expect(document.activeElement).toHaveClass('sk-dialog-body')
    expect(screen.queryByRole('tooltip')).not.toBeInTheDocument()
    // A tooltip inside mounts in the dialog, the top layer, not under it on the body
    focus(within(dialog).getByRole('button', { name: 'Close' }))
    const tip = await screen.findByRole('tooltip')
    expect(dialog.contains(tip)).toBe(true)
  })

  it('mounts a menu opened inside it in the dialog too', async () => {
    render(
      <Dialog open title="Actions" onClose={vi.fn()}>
        <SplitButton label="Go" onClick={vi.fn()} items={[{ label: 'Other', onSelect: vi.fn() }]} />
      </Dialog>,
    )
    const dialog = screen.getByRole('dialog', { name: 'Actions' })
    fireEvent.keyDown(within(dialog).getByRole('button', { name: 'More actions' }), {
      key: 'Enter',
    })
    expect(dialog.contains(await screen.findByRole('menu'))).toBe(true)
  })

  it('returns focus to the menu’s trigger when opened from a menu item (U7-7)', async () => {
    function FromMenu() {
      const [open, setOpen] = useState(false)
      return (
        <>
          <SplitButton
            label="Go"
            onClick={vi.fn()}
            items={[{ label: 'Options', onSelect: () => setOpen(true) }]}
          />
          <Dialog open={open} title="Options" onClose={() => setOpen(false)}>
            <p>Body</p>
          </Dialog>
        </>
      )
    }
    render(<FromMenu />)
    const trigger = screen.getByRole('button', { name: 'More actions' })
    fireEvent.keyDown(trigger, { key: 'Enter' })
    const item = await screen.findByRole('menuitem', { name: 'Options' })
    act(() => item.focus())
    fireEvent.click(item)
    const dialog = await screen.findByRole('dialog', { name: 'Options' })
    fireEvent.click(within(dialog).getByRole('button', { name: 'Close' }))
    expect(document.activeElement).toBe(trigger)
  })

  it('takes the first Escape while a layer outside it, such as a closing tooltip, is still open (U7-7)', () => {
    // A layer as Radix mounts one under the body, with its Escape handler on the document
    const layer = document.createElement('div')
    layer.setAttribute('data-radix-popper-content-wrapper', '')
    document.body.append(layer)
    const swallow = (event: KeyboardEvent) => {
      if (event.key === 'Escape') event.preventDefault()
    }
    document.addEventListener('keydown', swallow, { capture: true })
    try {
      const onClose = vi.fn()
      render(<Harness onClose={onClose} />)
      fireEvent.keyDown(document.activeElement!, { key: 'Escape' })
      expect(onClose).toHaveBeenCalledOnce()
      expect(screen.queryByRole('dialog')).toBeNull()
    } finally {
      document.removeEventListener('keydown', swallow, { capture: true })
      layer.remove()
    }
  })

  it('keeps the focus a field took as it mounted', () => {
    render(
      <Dialog open title="Context" onClose={vi.fn()}>
        <textarea aria-label="Context" autoFocus />
      </Dialog>,
    )
    expect(screen.getByRole('textbox', { name: 'Context' })).toHaveFocus()
  })

  it('closes on a click on the backdrop, not when a drag from inside ends there (UX6-7)', () => {
    const onClose = vi.fn()
    render(
      <Dialog open title="Context" onClose={onClose}>
        <textarea aria-label="Context" />
      </Dialog>,
    )
    const dialog = screen.getByRole('dialog', { name: 'Context' })
    // Selecting text in the field and letting go past the edge
    fireEvent.pointerDown(screen.getByRole('textbox', { name: 'Context' }))
    fireEvent.click(dialog)
    expect(onClose).not.toHaveBeenCalled()
    fireEvent.pointerDown(dialog)
    fireEvent.click(dialog)
    expect(onClose).toHaveBeenCalledOnce()
  })

  it('stays open when StrictMode mounts it twice', async () => {
    const onClose = vi.fn()
    render(
      <StrictMode>
        <Harness onClose={onClose} />
      </StrictMode>,
    )
    await act(() => new Promise((resolve) => setTimeout(resolve, 20)))
    expect(onClose).not.toHaveBeenCalled()
    expect(screen.getByRole('dialog', { name: 'Review with options' })).toHaveAttribute('open')
  })
})

describe('Tabs', () => {
  const tabs = [
    { id: 'findings', label: 'Findings', count: 4, content: <p>The findings</p> },
    { id: 'review', label: 'Review', content: <p>The draft</p> },
    { id: 'agent', label: 'Agent', content: <p>The trace</p> },
  ]

  it('follows the WAI-ARIA pattern: one tab stop, arrows, Home and End', async () => {
    render(<Tabs label="Panels" tabs={tabs} />)
    const list = screen.getByRole('tablist', { name: 'Panels' })
    const [findings, review, agent] = within(list).getAllByRole('tab')
    expect(findings).toHaveAttribute('aria-selected', 'true')
    expect(review).toHaveAttribute('tabindex', '-1')
    expect(screen.getByRole('tabpanel', { name: /Findings/ })).toHaveTextContent('The findings')
    focus(firstFocusable())
    expect(findings).toHaveFocus()
    fireEvent.keyDown(document.activeElement!, { key: 'ArrowRight' })
    expect(review).toHaveFocus()
    expect(review).toHaveAttribute('aria-selected', 'true')
    expect(screen.getByRole('tabpanel')).toHaveTextContent('The draft')
    fireEvent.keyDown(document.activeElement!, { key: 'End' })
    expect(agent).toHaveFocus()
    fireEvent.keyDown(document.activeElement!, { key: 'ArrowRight' })
    expect(findings).toHaveFocus()
    fireEvent.keyDown(document.activeElement!, { key: 'ArrowLeft' })
    expect(agent).toHaveFocus()
    fireEvent.keyDown(document.activeElement!, { key: 'Home' })
    expect(findings).toHaveAttribute('aria-selected', 'true')
    // Arrows with Command, Control or Option are the browser's
    fireEvent.keyDown(document.activeElement!, { key: 'ArrowRight', metaKey: true })
    fireEvent.keyDown(document.activeElement!, { key: 'ArrowRight', altKey: true })
    expect(findings).toHaveAttribute('aria-selected', 'true')
  })

  it('can be controlled', () => {
    const onSelect = vi.fn()
    render(<Tabs label="Panels" tabs={tabs} selected="agent" onSelect={onSelect} />)
    expect(screen.getByRole('tab', { name: 'Agent' })).toHaveAttribute('aria-selected', 'true')
    fireEvent.click(screen.getByRole('tab', { name: 'Review' }))
    expect(onSelect).toHaveBeenCalledWith('review')
    expect(screen.getByRole('tab', { name: 'Agent' })).toHaveAttribute('aria-selected', 'true')
  })
})

describe('Kbd and EmptyState', () => {
  it('Kbd draws sequences and chords, and names them', () => {
    render(
      <>
        <Kbd keys="g q" />
        <Kbd keys="shift+d" />
      </>,
    )
    expect(screen.getByRole('img', { name: 'g then q' })).toHaveTextContent('gthenq')
    expect(screen.getByRole('img', { name: 'Shift D' })).toHaveTextContent('⇧D')
  })

  it('EmptyState says why and what to do', () => {
    render(
      <EmptyState title="Not reviewed yet" action={<Button>Review</Button>}>
        Review runs the code review skill in a sandbox.
      </EmptyState>,
    )
    const state = screen.getByRole('status')
    expect(state).toHaveTextContent('Not reviewed yet')
    expect(state).toHaveTextContent('Review runs the code review skill in a sandbox.')
    expect(within(state).getByRole('button', { name: 'Review' })).toBeInTheDocument()
  })
})
