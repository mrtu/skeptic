import { render, screen, within } from '@testing-library/react'
import { describe, expect, it } from 'vitest'
import type { components } from '../../../api/schema'
import { TooltipProvider } from '../../../ui'
import { freshnessTooltip, PrHeader } from './PrHeader'

type PrDetail = components['schemas']['PrDetail']
type ReviewStatus = components['schemas']['ReviewStatus']

const HEAD = 'c5d0a6f1234567890abcdef1234567890abcdef3'
const REVIEWED = 'c1d0a6f1234567890abcdef1234567890abcdef3'
const GITHUB = 'https://github.com/org/repo'

function pr(review?: ReviewStatus, extra: Partial<PrDetail> = {}): PrDetail {
  return {
    number: 18301,
    title: 'Save experiments per org',
    author: 'ana',
    url: 'https://example.invalid/not-used',
    state: 'OPEN',
    head: HEAD,
    reviewState: 'reviewed',
    baseRef: 'master',
    heads: [],
    stackParents: [],
    linearIds: [],
    costSpentUsd: 7.12,
    costCapUsd: 30,
    ...(review ? { review } : {}),
    ...extra,
  }
}

const verdict = { text: 'Request changes', kind: 'REQUEST_CHANGES' } as const

function header(review?: ReviewStatus, extra: Partial<PrDetail> = {}) {
  render(
    <TooltipProvider>
      <PrHeader
        pr={pr(review, extra)}
        head={HEAD}
        counts={{ BLOCKER: 1, WARNING: 3 }}
        githubUrl={GITHUB}
        actions={<button type="button">Re-review</button>}
      />
    </TooltipProvider>,
  )
  return screen.getByRole('banner')
}

describe('the header line (UX §1.1)', () => {
  it('names the PR, its author, base and head, links the head and the PR to GitHub', () => {
    const line = header()
    expect(within(line).getByRole('heading', { level: 1 })).toHaveTextContent(
      'PR #18301 Save experiments per org',
    )
    expect(line).toHaveTextContent('ana')
    expect(line).toHaveTextContent('master')
    const links = within(line).getAllByRole('link')
    expect(links.map((a) => a.getAttribute('href'))).toEqual([
      `${GITHUB}/pull/18301`,
      `${GITHUB}/commit/${HEAD}`,
    ])
    for (const a of links) expect(a).toHaveAttribute('rel', 'noopener noreferrer')
    expect(within(line).getByRole('img', { name: '1 blocker, 3 warnings' })).toBeInTheDocument()
    expect(line).toHaveTextContent('$7.12')
    expect(within(line).getByRole('button', { name: 'Re-review' })).toBeInTheDocument()
  })

  it.each([
    ['none', 'Not reviewed'],
    ['current', 'Current'],
    ['stale', 'Stale'],
    ['rebased', 'Rebased'],
    ['unknown', 'Unknown'],
  ] as const)('shows the %s freshness as "%s"', (freshness, label) => {
    const line = header({
      freshness,
      running: false,
      runs: 1,
      next: 'NONE',
      ...(freshness === 'none' ? {} : { reviewedHead: REVIEWED, verdict }),
    })
    expect(line).toHaveTextContent(label)
    if (freshness === 'none') {
      expect(line).not.toHaveTextContent('Changes requested')
    } else {
      expect(line).toHaveTextContent('Changes requested')
    }
    // A verdict of an older head says which head it belongs to (UX §1.4)
    if (freshness === 'stale' || freshness === 'rebased' || freshness === 'unknown') {
      expect(line).toHaveTextContent(`at ${REVIEWED.slice(0, 7)}`)
    } else {
      expect(line).not.toHaveTextContent(`at ${REVIEWED.slice(0, 7)}`)
    }
  })

  it('shows a running review with its numbers', () => {
    const line = header({
      freshness: 'none',
      running: true,
      runs: 1,
      next: 'VIEW',
      lastRun: {
        kind: 'INITIAL',
        source: 'SKEPTIC',
        date: '2026-12-10T10:00:00Z',
        turns: 12,
        costUsd: 1.2,
      },
    })
    expect(line).toHaveTextContent('Running')
    expect(line).toHaveTextContent('12 turns · $1.20')
  })

  it('says in the tooltip which heads the freshness compares and what the rebase check found', () => {
    expect(
      freshnessTooltip(
        {
          freshness: 'stale',
          running: false,
          runs: 2,
          next: 'RE_REVIEW',
          reviewedHead: REVIEWED,
          rebase: {
            from: REVIEWED,
            to: HEAD,
            result: 'SUBSTANTIVE',
            recordedAt: '2026-12-10T10:00:00Z',
          },
        },
        HEAD,
      ),
    ).toBe('Reviewed at c1d0a6f, head c5d0a6f, rebase check: the changes differ')
  })

  it('keeps an untrusted title and verdict as text, bidi controls shown', () => {
    const line = header(
      {
        freshness: 'current',
        running: false,
        runs: 1,
        next: 'NONE',
        verdict: { text: '<b>Ship</b>‮ it', kind: 'OTHER' },
      },
      { title: '<img src=x onerror=alert(1)>' },
    )
    expect(line.querySelector('img, b')).toBeNull()
    expect(line).toHaveTextContent('<img src=x onerror=alert(1)>')
    expect(line).toHaveTextContent('<b>Ship</b>⟨U+202E⟩ it')
  })
})
