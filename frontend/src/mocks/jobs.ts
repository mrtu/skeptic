import { http, HttpResponse } from 'msw'

const mockJobs = [
  {
    id: '01JDJOB1234567890ABCDEFG',
    type: 'REVIEW',
    pr: 18287,
    head: 'a3b79471234567890abcdef1234567890abcdef1',
    status: 'SUCCEEDED',
    priority: 'user',
    attempt: 1,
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
    type: 'SYNC',
    pr: 18288,
    head: 'b4c89571234567890abcdef1234567890abcdef2',
    status: 'RUNNING',
    priority: 'poller',
    attempt: 1,
    createdAt: '2026-12-04T11:00:00Z',
    startedAt: '2026-12-04T11:00:02Z',
  },
  {
    id: '01JDJOB1234567890ABCDEFJ',
    type: 'REVIEW',
    pr: 18289,
    head: 'c5d99671234567890abcdef1234567890abcdef3',
    status: 'BUDGET_EXCEEDED',
    priority: 'user',
    attempt: 1,
    costUsd: 5.0,
    createdAt: '2026-12-04T12:00:00Z',
    startedAt: '2026-12-04T12:00:03Z',
    finishedAt: '2026-12-04T12:20:00Z',
    error: 'BUDGET_EXCEEDED: the review reached its budget',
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
          durationMs: 500,
        },
        {
          stage: 'skill',
          status: 'succeeded',
          durationMs: 850000,
        },
        {
          stage: 'lint',
          status: 'succeeded',
          durationMs: 2000,
        },
      ],
      permissionDenials: [],
      recentEvents: [
        {
          job: job.id,
          sequence: 1,
          at: job.startedAt || job.createdAt,
          type: 'started',
          summary: 'Job started',
          traceOffset: 0,
        },
        {
          job: job.id,
          sequence: 2,
          at: job.startedAt || job.createdAt,
          type: 'progress',
          summary: 'Reading plan',
          traceOffset: 1024,
        },
        {
          job: job.id,
          sequence: 3,
          at: job.finishedAt || job.startedAt || job.createdAt,
          type: 'completed',
          summary: 'Review completed',
          traceOffset: 125000,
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
      repeats: [{ cli: 'gh', argv: ['pr', 'view', '18287', '<b>x</b>'], call: 2, replayed: 1 }],
      truncated: false,
    })
  }),

  http.post('/api/jobs', async ({ request }) => {
    const body = (await request.json()) as any
    const newJob = {
      id: '01JDJOB' + Math.random().toString(36).substring(2, 15).toUpperCase(),
      type: body.type,
      pr: body.pr,
      head: body.head || 'a3b79471234567890abcdef1234567890abcdef1',
      // As the app sends a new job: the contract's status and priority, never the mock's own
      status: 'QUEUED',
      priority: 'user',
      attempt: 0,
      createdAt: new Date().toISOString(),
    }
    return HttpResponse.json(newJob, { status: 202 })
  }),

  http.post('/api/jobs/:id/cancel', ({ params }) => {
    const job = mockJobs.find((j) => j.id === params.id)
    if (!job) {
      return new HttpResponse(null, { status: 404 })
    }
    return HttpResponse.json({ ...job, status: 'CANCELLED' }, { status: 202 })
  }),

  http.post('/api/jobs/:id/resume', ({ params }) => {
    const job = mockJobs.find((j) => j.id === params.id)
    if (!job) {
      return new HttpResponse(null, { status: 404 })
    }
    return HttpResponse.json({ ...job, status: 'RUNNING' }, { status: 202 })
  }),

  // F13-5: a stopped job ends CANCELLED for good
  http.post('/api/jobs/:id/dismiss', ({ params }) => {
    const job = mockJobs.find((j) => j.id === params.id)
    if (!job) {
      return new HttpResponse(null, { status: 404 })
    }
    if (job.status !== 'BUDGET_EXCEEDED' && job.status !== 'INTERRUPTED') {
      return HttpResponse.json(
        {
          title: 'Conflict',
          status: 409,
          detail: `Job ${job.id} is ${job.status} and can't be dismissed`,
        },
        { status: 409, headers: { 'Content-Type': 'application/problem+json' } },
      )
    }
    return HttpResponse.json(
      {
        ...job,
        status: 'CANCELLED',
        error: 'DISMISSED: dismissed by the user, so it will not be resumed',
      },
      { status: 202 },
    )
  }),

  http.get('/api/jobs/:id/events', ({ params }) => {
    const job = mockJobs.find((j) => j.id === params.id)
    if (!job) {
      return new HttpResponse(null, { status: 404 })
    }

    // MSW doesn't fully support SSE streaming, so this is a placeholder
    // In the real app, the browser will connect to the actual SSE endpoint
    const encoder = new TextEncoder()
    const stream = new ReadableStream({
      start(controller) {
        // Send a few mock events
        const events = [
          {
            job: job.id,
            sequence: 4,
            at: new Date().toISOString(),
            type: 'progress',
            summary: 'Processing files',
            traceOffset: 10000,
          },
        ]

        events.forEach((event, i) => {
          setTimeout(() => {
            const data = `event: job-event\nid: ${event.sequence}\ndata: ${JSON.stringify(event)}\n\n`
            controller.enqueue(encoder.encode(data))

            if (i === events.length - 1) {
              const endData = `event: end\ndata: ${JSON.stringify(job)}\n\n`
              controller.enqueue(encoder.encode(endData))
              controller.close()
            }
          }, i * 1000)
        })
      },
    })

    return new HttpResponse(stream, {
      headers: {
        'Content-Type': 'text/event-stream',
        'Cache-Control': 'no-cache',
        Connection: 'keep-alive',
      },
    })
  }),
]
