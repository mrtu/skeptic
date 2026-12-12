import { http, HttpResponse } from 'msw'
import type { components } from '../api/schema'

type PrSummary = components['schemas']['PrSummary']
type ReviewRun = components['schemas']['ReviewRun']
type PrDetail = components['schemas']['PrDetail']

const OPUS_RUN = { source: 'SKEPTIC', model: 'opus', effort: 'high' } as const

function run(fields: Omit<ReviewRun, 'source'>): ReviewRun {
  return { ...OPUS_RUN, ...fields }
}

/**
 * One PR in each freshness state of `ReviewStatus` (UX §3.2), plus a review that is running, with `findingCounts`
 * (open and regressed per severity) as `PrsController.PrSummary` sends them.
 */
const mockPrs: PrSummary[] = [
  {
    number: 18287,
    title: 'Add experiment validation',
    author: 'alice',
    url: 'https://github.com/netspringio/netspring/pull/18287',
    state: 'OPEN',
    head: 'a3b79471234567890abcdef1234567890abcdef1',
    reviewedHead: 'a3b79471234567890abcdef1234567890abcdef1',
    reviewState: 'reviewed',
    findingCounts: { WARNING: 2, SUGGESTION: 3, NIT: 1 },
    updatedAt: '2026-12-04T10:00:00Z',
    review: {
      freshness: 'current',
      running: false,
      reviewedHead: 'a3b79471234567890abcdef1234567890abcdef1',
      verdict: { text: 'Approve with minor fixes', kind: 'OTHER' },
      runs: 1,
      lastRun: run({
        kind: 'INITIAL',
        date: '2026-12-04T09:40:00Z',
        head: 'a3b79471234567890abcdef1234567890abcdef1',
        job: '01JDJOB1234567890ABCDEFG',
        status: 'SUCCEEDED',
        costUsd: 2.45,
        turns: 31,
        verdict: { text: 'Approve with minor fixes', kind: 'OTHER' },
        findings: { WARNING: 2, SUGGESTION: 3, NIT: 1 },
      }),
      next: 'NONE',
    },
  },
  {
    number: 18288,
    title: 'Fix dashboard rendering issue',
    author: 'bob',
    url: 'https://github.com/netspringio/netspring/pull/18288',
    state: 'OPEN',
    head: 'b4c89571234567890abcdef1234567890abcdef2',
    reviewState: 'running',
    findingCounts: {},
    updatedAt: '2026-12-04T11:00:00Z',
    review: {
      freshness: 'none',
      running: true,
      runs: 1,
      lastRun: run({
        kind: 'INITIAL',
        date: '2026-12-04T11:00:00Z',
        head: 'b4c89571234567890abcdef1234567890abcdef2',
        job: '01JEX0RVNG00000000000000R1',
        status: 'RUNNING',
        model: 'opus',
        effort: 'high',
        // No turns or cost: the app has them only once a call ends (UX §1.4), the queue reads the job's events
        context: 'Focus on the org scoping of archived experiments.',
      }),
      next: 'VIEW',
    },
  },
  {
    number: 18301,
    title: 'Save experiments per org',
    author: 'ana',
    url: 'https://github.com/netspringio/netspring/pull/18301',
    state: 'OPEN',
    head: 'c5d0a6f1234567890abcdef1234567890abcdef3',
    reviewedHead: 'c1d0a6f1234567890abcdef1234567890abcdef3',
    reviewState: 'behind',
    findingCounts: { BLOCKER: 1, WARNING: 3, SUGGESTION: 2 },
    updatedAt: '2026-12-08T15:00:00Z',
    review: {
      freshness: 'stale',
      running: false,
      reviewedHead: 'c1d0a6f1234567890abcdef1234567890abcdef3',
      verdict: { text: 'Request changes', kind: 'REQUEST_CHANGES' },
      runs: 2,
      lastRun: run({
        kind: 'RE_REVIEW',
        date: '2026-12-08T13:00:00Z',
        head: 'c1d0a6f1234567890abcdef1234567890abcdef3',
        job: '01JEX0STA1E000000000000002',
        status: 'SUCCEEDED',
        costUsd: 4.1,
        turns: 44,
        verdict: { text: 'Request changes', kind: 'REQUEST_CHANGES' },
        context: 'Check the org scoping in the DAO first.',
        findings: { BLOCKER: 1, WARNING: 3, SUGGESTION: 2 },
      }),
      rebase: {
        from: 'c1d0a6f1234567890abcdef1234567890abcdef3',
        to: 'c5d0a6f1234567890abcdef1234567890abcdef3',
        result: 'SUBSTANTIVE',
        recordedAt: '2026-12-08T15:00:00Z',
      },
      next: 'RE_REVIEW',
    },
  },
  {
    number: 18302,
    title: 'Archive flag',
    author: 'rui',
    url: 'https://github.com/netspringio/netspring/pull/18302',
    state: 'OPEN',
    head: 'd6e1b7a1234567890abcdef1234567890abcdef4',
    reviewedHead: 'd2e1b7a1234567890abcdef1234567890abcdef4',
    reviewState: 'behind',
    findingCounts: { WARNING: 1 },
    updatedAt: '2026-12-09T09:00:00Z',
    review: {
      freshness: 'rebased',
      running: false,
      reviewedHead: 'd2e1b7a1234567890abcdef1234567890abcdef4',
      verdict: { text: 'Approve', kind: 'APPROVE' },
      runs: 1,
      lastRun: run({
        kind: 'INITIAL',
        date: '2026-12-08T17:00:00Z',
        head: 'd2e1b7a1234567890abcdef1234567890abcdef4',
        job: '01JEX0REBA5ED0000000000003',
        status: 'SUCCEEDED',
        costUsd: 3.02,
        turns: 27,
        verdict: { text: 'Approve', kind: 'APPROVE' },
        findings: { WARNING: 1 },
      }),
      rebase: {
        from: 'd2e1b7a1234567890abcdef1234567890abcdef4',
        to: 'd6e1b7a1234567890abcdef1234567890abcdef4',
        result: 'REBASE_ONLY',
        recordedAt: '2026-12-09T09:00:00Z',
      },
      next: 'CARRY_FORWARD',
    },
  },
  {
    number: 18303,
    title: 'Fix tz parsing',
    author: 'joe',
    url: 'https://github.com/netspringio/netspring/pull/18303',
    state: 'OPEN',
    head: 'e7f2c8b1234567890abcdef1234567890abcdef5',
    reviewedHead: 'e3f2c8b1234567890abcdef1234567890abcdef5',
    reviewState: 'behind',
    findingCounts: { SUGGESTION: 1, NIT: 2 },
    updatedAt: '2026-12-09T12:00:00Z',
    review: {
      freshness: 'unknown',
      running: false,
      reviewedHead: 'e3f2c8b1234567890abcdef1234567890abcdef5',
      verdict: { text: 'Comment', kind: 'COMMENT' },
      runs: 1,
      lastRun: {
        kind: 'INITIAL',
        source: 'FILE_LOG',
        date: '2026-12-07',
        head: 'e3f2c8b',
        verdict: { text: 'Comment', kind: 'COMMENT' },
      },
      next: 'SYNC',
    },
  },
  {
    number: 18304,
    title: 'Nightly cleanup',
    author: 'ana',
    url: 'https://github.com/netspringio/netspring/pull/18304',
    state: 'OPEN',
    head: 'f803d9c1234567890abcdef1234567890abcdef6',
    reviewState: 'none',
    findingCounts: {},
    updatedAt: '2026-12-03T08:00:00Z',
    review: { freshness: 'none', running: false, runs: 0, next: 'REVIEW' },
  },
]

/** Each PR's review history, newest first: its last run, and the runs before it. */
const earlierRuns: Record<number, ReviewRun[]> = {
  18301: [
    run({
      kind: 'INITIAL',
      date: '2026-12-06T10:00:00Z',
      head: 'c0d0a6f1234567890abcdef1234567890abcdef3',
      job: '01JEX0STA1E000000000000001',
      status: 'SUCCEEDED',
      costUsd: 5.2,
      turns: 52,
      verdict: { text: 'Request changes', kind: 'REQUEST_CHANGES' },
      findings: { BLOCKER: 2, WARNING: 3, SUGGESTION: 2 },
    }),
  ],
  18303: [
    {
      kind: 'HUMAN_PASS',
      source: 'FILE_LOG',
      date: '2026-12-06',
      head: 'e1f2c8b',
    },
  ],
}

function history(n: number): ReviewRun[] {
  const pr = mockPrs.find((p) => p.number === n)
  const last = pr?.review?.lastRun
  return [...(last ? [last] : []), ...(earlierRuns[n] ?? [])]
}

/** A PR's detail as the app sends it, from the queue's summary. For tests that change one field. */
export function mockPrDetail(n: number): PrDetail | undefined {
  const pr = mockPrs.find((p) => p.number === n)
  if (!pr) return undefined
  return {
    ...pr,
    baseRef: 'master',
    mergeBase: '438752d1234567890abcdef1234567890abcdef0',
    baseTip: '438752d1234567890abcdef1234567890abcdef0',
    heads: [
      {
        head: pr.head!,
        mergeBase: '438752d1234567890abcdef1234567890abcdef0',
        syncedAt: '2026-12-04T10:00:00Z',
        analysed: true,
        indexed: true,
      },
    ],
    stackParents: [],
    linearIds: ['OA-1234'],
    reviewFilePath: '/Users/joao/pr-analysis/OA-1234_pr_18287_review.md',
    costSpentUsd: 2.45,
    costCapUsd: 30.0,
    body: 'This PR adds validation for experiment creation.',
  }
}

export const prsHandlers = [
  http.get('/api/prs', () => {
    return HttpResponse.json(mockPrs)
  }),

  http.get('/api/prs/:n/reviews', ({ params }) => {
    const n = Number(params.n)
    if (!mockPrs.some((p) => p.number === n)) {
      return HttpResponse.json(
        { title: 'Not Found', status: 404, detail: `PR ${String(params.n)} is not synced` },
        { status: 404, headers: { 'Content-Type': 'application/problem+json' } },
      )
    }
    return HttpResponse.json(history(n))
  }),

  http.get('/api/prs/:n', ({ params }) => {
    const detail = mockPrDetail(Number(params.n))
    return detail
      ? HttpResponse.json(detail)
      : HttpResponse.json(
          {
            title: 'Not Found',
            status: 404,
            detail: `PR ${String(params.n)} is not synced`,
            instance: `/api/prs/${String(params.n)}`,
          },
          { status: 404, headers: { 'Content-Type': 'application/problem+json' } },
        )
  }),

  http.get('/api/prs/:n/files', () => {
    return HttpResponse.json([
      {
        path: 'polymon/handlers/ExperimentHandler.java',
        change: 'MODIFIED',
        additions: 15,
        deletions: 3,
        binary: false,
        layer: 'polymon',
        viewed: true,
        findingCount: 2,
      },
      {
        path: 'polymon/handlers/ValidationService.java',
        change: 'ADDED',
        additions: 42,
        deletions: 0,
        binary: false,
        layer: 'polymon',
        viewed: false,
        findingCount: 1,
      },
    ])
  }),

  http.get('/api/prs/:n/diff', ({ request }) => {
    const url = new URL(request.url)
    const path = url.searchParams.get('path') || 'polymon/handlers/ExperimentHandler.java'

    return HttpResponse.json({
      path,
      change: 'MODIFIED',
      binary: false,
      mergeBase: '438752d1234567890abcdef1234567890abcdef0',
      head: 'a3b79471234567890abcdef1234567890abcdef1',
      hunks: [
        {
          baseStart: 100,
          baseCount: 5,
          headStart: 100,
          headCount: 10,
          section: 'validateExperiment()',
          lines: [
            {
              kind: 'CONTEXT',
              baseLine: 100,
              headLine: 100,
              text: '    public void validateExperiment(Experiment exp) {',
            },
            { kind: 'CONTEXT', baseLine: 101, headLine: 101, text: '        if (exp == null) {' },
            {
              kind: 'REMOVED',
              baseLine: 102,
              text: '            throw new IllegalArgumentException("null");',
            },
            {
              kind: 'ADDED',
              headLine: 102,
              text: '            throw new IllegalArgumentException("Experiment cannot be null");',
            },
            { kind: 'ADDED', headLine: 103, text: '        }' },
            {
              kind: 'ADDED',
              headLine: 104,
              text: '        if (exp.name() == null || exp.name().isEmpty()) {',
            },
            {
              kind: 'ADDED',
              headLine: 105,
              text: '            throw new IllegalArgumentException("Experiment name is required");',
            },
            { kind: 'CONTEXT', baseLine: 103, headLine: 106, text: '        }' },
          ],
        },
      ],
    })
  }),

  http.get('/api/prs/:n/threads', () => {
    return HttpResponse.json([
      {
        id: 'thread-1',
        path: 'polymon/handlers/ExperimentHandler.java',
        line: 102,
        side: 'HEAD',
        resolved: false,
        commit: 'a3b79471234567890abcdef1234567890abcdef1',
        originalCommit: '9f1c2d3e4b5a69788796a5b4c3d2e1f00f1e2d3c',
        originalLine: 100,
        outdated: false,
        comments: [
          {
            author: 'charlie',
            body: 'Should we validate the name format here?',
            createdAt: '2026-12-04T09:00:00Z',
          },
          {
            author: 'alice',
            body: 'Good point, I will add that.',
            createdAt: '2026-12-04T09:15:00Z',
          },
        ],
      },
    ])
  }),

  http.get('/api/prs/:n/review-file', () => {
    return HttpResponse.json({
      path: '/Users/joao/pr-analysis/OA-1234_pr_18287_review.md',
      raw: `# PR #18287 Review - Add experiment validation

| Review metadata | |
|---|---|
| PR | 18287 |
| Repo | netspring |
| Author | alice |
| Reviewed at head | a3b79471234567890abcdef1234567890abcdef1 |

## Summary

This PR adds validation for experiment creation.

## Findings

#### Warnings (should fix)

##### 18287-W1 - Incomplete validation

Missing validation for experiment name format.

- **Where:** \`polymon/handlers/ExperimentHandler.java:102-105\`
- **Raised:** 2026-12-04 · **Status:** Open

## Verdict

Approve with minor fixes.`,
      metadata: {
        pr: 18287,
        reviewedAt: 'a3b79471234567890abcdef1234567890abcdef1',
        verdict: 'Approve with minor fixes',
      },
    })
  }),

  http.get('/api/prs/:n/viewed', ({ request }) => {
    const url = new URL(request.url)
    const path = url.searchParams.get('path')
    return HttpResponse.json({
      viewed: path === 'polymon/handlers/ExperimentHandler.java',
    })
  }),

  http.put('/api/prs/:n/viewed', () => {
    return new HttpResponse(null, { status: 200 })
  }),
]
