import { http, HttpResponse } from 'msw'

const mockJobs = [
  {
    id: '01JDJOB1234567890ABCDEFG',
    type: 'review',
    pr: 18287,
    head: 'a3b79471234567890abcdef1234567890abcdef1',
    status: 'succeeded',
    priority: 10,
    sessionId: 'session-123',
    model: 'claude-opus-5-5',
    effort: 'xhigh',
    cliVersion: '2.1.322',
    skillHash: 'abc123',
    costUsd: 2.45,
    tokens: 125000,
    turns: 12,
    createdAt: '2026-12-04T10:00:00Z',
    startedAt: '2026-12-04T10:00:05Z',
    finishedAt: '2026-12-04T10:15:30Z',
  },
  {
    id: '01JDJOB1234567890ABCDEFH',
    type: 'sync',
    pr: 18288,
    head: 'b4c89571234567890abcdef1234567890abcdef2',
    status: 'running',
    priority: 20,
    createdAt: '2026-12-04T11:00:00Z',
    startedAt: '2026-12-04T11:00:02Z',
  },
]

export const jobsHandlers = [
  http.get('/api/jobs', ({ request }) => {
    const url = new URL(request.url)
    const pr = url.searchParams.get('pr')
    const status = url.searchParams.get('status')

    let filtered = mockJobs
    if (pr) {
      filtered = filtered.filter((j) => j.pr === Number(pr))
    }
    if (status) {
      filtered = filtered.filter((j) => j.status === status)
    }

    return HttpResponse.json(filtered)
  }),

  http.get('/api/jobs/:id', ({ params }) => {
    const job = mockJobs.find((j) => j.id === params.id)
    if (!job) {
      return new HttpResponse(null, { status: 404 })
    }

    return HttpResponse.json({
      ...job,
      stages: [
        {
          stage: 'preflight',
          status: 'succeeded',
          duration: 500,
        },
        {
          stage: 'skill',
          status: 'succeeded',
          duration: 850000,
        },
        {
          stage: 'lint',
          status: 'succeeded',
          duration: 2000,
        },
      ],
      events: [
        {
          sequence: 1,
          type: 'started',
          summary: 'Job started',
          traceByteOffset: 0,
        },
        {
          sequence: 2,
          type: 'progress',
          summary: 'Reading plan',
          traceByteOffset: 1024,
        },
        {
          sequence: 3,
          type: 'completed',
          summary: 'Review completed',
          traceByteOffset: 125000,
        },
      ],
    })
  }),

  http.get('/api/jobs/:id/trace', ({ request }) => {
    const url = new URL(request.url)
    const fromByte = Number(url.searchParams.get('fromByte') || '0')

    return HttpResponse.json({
      fromByte,
      toByte: fromByte + 2048,
      totalBytes: 125000,
      lines: [
        {
          byteOffset: fromByte,
          text: '{"type":"tool_use","name":"plan"}',
        },
        {
          byteOffset: fromByte + 512,
          text: '{"type":"tool_result","content":[{"type":"text","text":"..."}]}',
        },
        {
          byteOffset: fromByte + 1024,
          text: '{"type":"tool_use","name":"source","arguments":{"path":"polymon/handlers/ExperimentHandler.java"}}',
        },
      ],
    })
  }),

  http.get('/api/jobs/:id/canary', () => {
    return HttpResponse.json({
      attempts: [
        {
          timestamp: '2026-12-04T10:00:10Z',
          duringToolCall: false,
          source: 'skill-preamble',
        },
        {
          timestamp: '2026-12-04T10:05:30Z',
          duringToolCall: true,
          source: 'gh-shim',
        },
      ],
      verdict: 'pass',
    })
  }),

  http.get('/api/jobs/:id/replay-misses', () => {
    return HttpResponse.json({
      misses: [
        {
          cli: 'gh',
          argv: ['api', 'repos/netspringio/netspring/unknown-endpoint'],
        },
      ],
    })
  }),

  http.post('/api/jobs', async ({ request }) => {
    const body = (await request.json()) as any
    const newJob = {
      id: '01JDJOB' + Math.random().toString(36).substring(2, 15).toUpperCase(),
      type: body.type,
      pr: body.pr,
      head: body.head || 'a3b79471234567890abcdef1234567890abcdef1',
      status: 'queued',
      priority: 10,
      createdAt: new Date().toISOString(),
    }
    return HttpResponse.json(newJob, { status: 202 })
  }),

  http.post('/api/jobs/:id/cancel', ({ params }) => {
    const job = mockJobs.find((j) => j.id === params.id)
    if (!job) {
      return new HttpResponse(null, { status: 404 })
    }
    return HttpResponse.json({ ...job, status: 'cancelled' }, { status: 202 })
  }),

  http.post('/api/jobs/:id/resume', ({ params }) => {
    const job = mockJobs.find((j) => j.id === params.id)
    if (!job) {
      return new HttpResponse(null, { status: 404 })
    }
    return HttpResponse.json({ ...job, status: 'running' }, { status: 202 })
  }),
]
