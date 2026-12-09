import { http, HttpResponse } from 'msw'

const mockFindings = [
  {
    key: '01JDABCDEF1234567890ABCDEFG',
    pr: 18287,
    fileId: '18287-W1',
    severity: 'WARNING',
    title: 'Incomplete validation',
    body: 'Missing validation for experiment name format.\n\nThe experiment name should follow a specific pattern to avoid issues downstream.',
    introduced: 'INTRODUCED',
    origin: 'SUBMISSION',
    status: 'OPEN',
    anchors: [
      {
        commit: 'a3b79471234567890abcdef1234567890abcdef1',
        path: 'polymon/handlers/ExperimentHandler.java',
        side: 'HEAD',
        lines: { start: 102, end: 105 },
        role: 'PRIMARY',
        derived: false,
      },
    ],
    flow: [
      {
        symbol: 'io.netspring.polymon.handlers.ExperimentHandler#validateExperiment(Experiment)',
        path: 'polymon/handlers/ExperimentHandler.java',
        line: 100,
        note: 'Validation starts here',
        computed: false,
      },
      {
        path: 'polymon/handlers/ExperimentHandler.java',
        line: 102,
        note: 'Name validation should be added here',
        computed: true,
      },
    ],
    pendingEdits: [],
  },
  {
    key: '01JDABCDEF1234567890ABCDEFH',
    pr: 18287,
    fileId: '18287-W2',
    severity: 'WARNING',
    title: 'Missing null check',
    body: 'Method should check for null before dereferencing.\n\n```java\nif (experiment != null) {\n    // safe to use\n}\n```',
    introduced: 'INTRODUCED',
    origin: 'SUBMISSION',
    status: 'OPEN',
    anchors: [
      {
        commit: 'a3b79471234567890abcdef1234567890abcdef1',
        path: 'polymon/handlers/ValidationService.java',
        side: 'HEAD',
        lines: { start: 25, end: 30 },
        role: 'PRIMARY',
        derived: false,
      },
    ],
    flow: [],
    pendingEdits: [],
  },
  {
    key: '01JDABCDEF1234567890ABCDEFI',
    pr: 18287,
    fileId: '18287-B1',
    severity: 'BLOCKER',
    title: 'Potential SQL injection',
    body: 'User input is concatenated directly into SQL query without sanitisation.\n\n**Attack vector:** An attacker could inject malicious SQL through the experiment name parameter.\n\nRemote image test: ![remote](https://evil.com/tracking.gif)',
    introduced: 'INTRODUCED',
    origin: 'FILE',
    status: 'OPEN',
    anchors: [
      {
        commit: 'a3b79471234567890abcdef1234567890abcdef1',
        path: 'polymon/db/QueryBuilder.java',
        side: 'HEAD',
        lines: { start: 45, end: 48 },
        role: 'PRIMARY',
        derived: false,
      },
    ],
    flow: [
      {
        path: 'polymon/db/QueryBuilder.java',
        line: 45,
        note: 'User input received',
        computed: false,
      },
      {
        path: 'polymon/db/QueryBuilder.java',
        line: 47,
        note: 'Input concatenated into query string',
        computed: false,
      },
    ],
    pendingEdits: [],
  },
]

const mockHints = [
  {
    id: '01JDABCDEF1234567890ABCDEHINT',
    kind: 'TEST_GAP',
    text: 'Consider adding tests for the validation edge cases.',
    state: 'ACTIVE',
    unit: 'unit-1',
    anchor: {
      commit: 'a3b79471234567890abcdef1234567890abcdef1',
      path: 'polymon/handlers/ExperimentHandler.java',
      side: 'HEAD',
      lines: { start: 100, end: 110 },
      role: 'PRIMARY',
      derived: false,
    },
  },
]

export const findingsHandlers = [
  http.get('/api/prs/:n/findings', () => {
    return HttpResponse.json(mockFindings)
  }),

  http.get('/api/prs/:n/hints', () => {
    return HttpResponse.json(mockHints)
  }),

  http.patch('/api/findings/:key', async ({ request, params }) => {
    const body = (await request.json()) as any
    const finding = mockFindings.find((f) => f.key === params.key)
    if (!finding) {
      return new HttpResponse(null, { status: 404 })
    }

    // Update the mock finding based on the request
    if (body.severity) {
      finding.severity = body.severity
    }
    if (body.text?.body) {
      finding.body = body.text.body
    }
    if (body.text?.title) {
      finding.title = body.text.title
    }

    return HttpResponse.json(finding)
  }),

  // F13-2: an edit a review's own export closed because the review file had closed its finding
  http.get('/api/prs/:n/closed-edits', () => {
    return HttpResponse.json([
      {
        id: '01JDCLOSED1234567890ABCDEF',
        finding: mockFindings[0].key,
        kind: 'severity',
        payload: { from: 'WARNING', severity: 'NIT' },
        by: 'user',
        createdAt: '2026-12-04T09:00:00Z',
        state: 'REPLACED',
        lapsed: true,
        reason: `${mockFindings[0].fileId} is no longer in the Findings section and the log closes it`,
        closedBy: '01JDJOB1234567890ABCDEFG',
        closedAt: '2026-12-04T10:01:00Z',
      },
    ])
  }),

  http.post('/api/prs/:n/export', () => {
    return HttpResponse.json({
      id: '01JDEXPORT1234567890ABCDEF',
      type: 'export',
      pr: 18287,
      status: 'queued',
      createdAt: new Date().toISOString(),
    })
  }),
]
