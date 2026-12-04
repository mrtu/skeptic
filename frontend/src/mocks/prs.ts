import { http, HttpResponse } from 'msw'

const mockPrs = [
  {
    number: 18287,
    title: 'Add experiment validation',
    author: 'alice',
    url: 'https://github.com/netspringio/netspring/pull/18287',
    state: 'OPEN',
    head: 'a3b79471234567890abcdef1234567890abcdef1',
    reviewedHead: 'a3b79471234567890abcdef1234567890abcdef1',
    reviewState: 'reviewed',
    findingCounts: { BLOCKER: 0, WARNING: 2, SUGGESTION: 3, NIT: 1 },
    updatedAt: '2026-12-04T10:00:00Z',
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
  },
]

export const prsHandlers = [
  http.get('/api/prs', () => {
    return HttpResponse.json(mockPrs)
  }),

  http.get('/api/prs/:n', ({ params }) => {
    const pr = mockPrs.find((p) => p.number === Number(params.n))
    if (!pr) {
      return new HttpResponse(null, { status: 404 })
    }

    return HttpResponse.json({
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
    })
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
