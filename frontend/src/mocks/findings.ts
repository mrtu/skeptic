import { http, HttpResponse } from 'msw'

const mockFindings = [
  {
    key: '01JDABCDEF1234567890ABCDEFG',
    fileId: '18287-W1',
    severity: 'WARNING',
    title: 'Incomplete validation',
    introduced: 'introduced',
    origin: 'submission',
    status: 'open',
    verdict: null,
    verdictReason: null,
    mismatchFlags: [],
    anchors: [
      {
        commit: 'a3b79471234567890abcdef1234567890abcdef1',
        path: 'polymon/handlers/ExperimentHandler.java',
        side: 'HEAD',
        lines: { start: 102, end: 105 },
        role: 'primary',
        derived: false,
      },
    ],
    flow: [
      {
        symbol: 'io.netspring.polymon.handlers.ExperimentHandler#validateExperiment(Experiment)',
        path: 'polymon/handlers/ExperimentHandler.java',
        line: 100,
        note: 'Validation starts here',
      },
    ],
    text: 'Missing validation for experiment name format.',
  },
  {
    key: '01JDABCDEF1234567890ABCDEFH',
    fileId: '18287-W2',
    severity: 'WARNING',
    title: 'Missing null check',
    introduced: 'introduced',
    origin: 'submission',
    status: 'open',
    verdict: null,
    verdictReason: null,
    mismatchFlags: [],
    anchors: [
      {
        commit: 'a3b79471234567890abcdef1234567890abcdef1',
        path: 'polymon/handlers/ValidationService.java',
        side: 'HEAD',
        lines: { start: 25, end: 30 },
        role: 'primary',
        derived: false,
      },
    ],
    flow: [],
    text: 'Method should check for null before dereferencing.',
  },
]

const mockHints = [
  {
    key: '01JDABCDEF1234567890ABCDEFI',
    kind: 'test-gap',
    text: 'Consider adding tests for the validation edge cases.',
    unit: 'unit-1',
    anchor: {
      commit: 'a3b79471234567890abcdef1234567890abcdef1',
      path: 'polymon/handlers/ExperimentHandler.java',
      side: 'HEAD',
      lines: { start: 100, end: 110 },
      role: 'primary',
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
    if (body.text) {
      finding.text = body.text
    }

    return HttpResponse.json(finding)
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
