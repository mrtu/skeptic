// The thread mocks send what the app sends (wave THR review, T6-9, X-1): the job stream ends as the app's
// JobEventsController ends it, a closed finding has no body, and a thread takes no user message from 199 on
import { describe, expect, it } from 'vitest'
import { liveFinding, THREAD_FINDING_KEY } from '../../mocks/findings'
import { useThreadServer } from './test-utils'

const { configure, mock } = useThreadServer()

async function thread() {
  const response = await fetch(`/api/findings/${THREAD_FINDING_KEY}/thread`)
  return (await response.json()) as { readOnly: boolean; running?: { id: string } }
}

describe('the thread mocks', () => {
  it("end a reply's stream with its ending event, the job's status, then end", async () => {
    configure({ running: true, runningReads: 1 })
    const job = (await thread()).running?.id
    expect(job).toBeDefined()
    // The next read ends the reply
    expect((await thread()).running).toBeUndefined()
    const stream = await (await fetch(`/api/jobs/${job}/events`)).text()
    const events = [...stream.matchAll(/event: (\S+)\n(?:id: \S+\n)?data: (.*)\n/g)].map(
      ([, name, data]) => ({
        name,
        data: JSON.parse(data) as { type?: string; status?: string },
      }),
    )
    const last = events.slice(-3)
    expect(last.map((e) => e.name)).toEqual(['job-event', 'job', 'end'])
    expect(last[0].data.type).toBe('succeeded')
    expect(last[1].data.status).toBe('SUCCEEDED')
  })

  it('serve a closed finding without a body, as the app does', () => {
    configure({ reopenProposal: true })
    const finding = liveFinding(THREAD_FINDING_KEY)!
    expect(finding.status).toBe('FIXED')
    expect(finding.body).toBeUndefined()
  })

  it('make a thread read-only at 199 messages, leaving room for an answer', async () => {
    configure({})
    const main = mock().state.threads.get(THREAD_FINDING_KEY)!
    const message = main.messages[0]
    main.messages = Array.from({ length: 198 }, (_, i) => ({ ...message, id: `${i}` }))
    expect((await thread()).readOnly).toBe(false)
    main.messages.push({ ...message, id: '198' })
    expect((await thread()).readOnly).toBe(true)
  })
})
