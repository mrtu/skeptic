// A finding opened with its thread (THR-6) on the thread mocks: the conversation, Send and Note, the running reply,
// the refusals, and the proposals with accept and reject. Every mutation carries the session token
import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { describe, expect, it } from 'vitest'
import { STALE_FINDING_KEY, THREAD_FINDING_KEY } from '../../mocks/findings'
import type { AskRefusal } from '../../mocks/threads'
import { CodeRefResolverContext, formatCodeRef, type CodeRefResolver } from '../refs'
import { FindingDetail } from './FindingDetail'
import { POST_REFUSALS } from './limits'
import {
  FakeEventSource,
  pasteInto,
  renderWithClient,
  useThreadServer,
  WithFindings,
} from './test-utils'

const PR = 18287
const { server, configure, mock } = useThreadServer()

function open(key = THREAD_FINDING_KEY) {
  return renderWithClient(
    <WithFindings pr={PR}>
      {(findings) => {
        const finding = findings.find((f) => f.key === key)
        return finding ? (
          <FindingDetail pr={PR} finding={finding} onBack={() => {}} pollMs={10} />
        ) : null
      }}
    </WithFindings>,
  )
}

const messages = () => screen.findByRole('list', { name: 'Messages' })
/** The thread's messages, without the proposals listed inside them. */
const itemsOf = (list: HTMLElement) => [...list.querySelectorAll<HTMLElement>(':scope > li')]
const mutations = () => mock().state.requests
const lastMutation = () => mutations()[mutations().length - 1]

function button(name: string | RegExp) {
  return screen.getByRole('button', { name })
}

describe('the thread', () => {
  it('lists every author oldest first, with marks, heads, the cost in a tooltip and the context as data', async () => {
    open()
    const list = await messages()
    const items = itemsOf(list)
    expect(items.map((i) => i.className.match(/thr-msg-(user|agent|system)/)?.[1])).toEqual([
      'user',
      'agent',
      'system',
    ])
    expect(within(items[0]).getByRole('img', { name: 'Written by you' })).toBeInTheDocument()
    expect(within(items[1]).getAllByRole('img', { name: /Written by the agent/ })[0]).toBeTruthy()
    expect(within(items[2]).getByRole('img', { name: 'Skeptic, in its own words' })).toBeTruthy()
    expect(items[2]).toHaveTextContent('The agent gave no reply (ASK_NO_REPLY).')
    // The head as a SHA, and the agent's cost in the tooltip of its name
    expect(within(items[0]).getByLabelText(/^Commit a3b7947/)).toBeInTheDocument()
    fireEvent.focus(within(items[1]).getByText('Skeptic'))
    expect(await screen.findByRole('tooltip')).toHaveTextContent('Reply cost $0.09')
    // The attached context: collapsed, counted, a code block of text
    const context = within(items[0]).getByText('Attached context (2 lines, data)')
    expect(context.closest('details')).not.toHaveAttribute('open')
    expect(items[0].querySelector('pre code')).toHaveTextContent('OrgFilter.doFilter')
    // The tab counts
    expect(screen.getByRole('tab', { name: /Thread/ })).toHaveTextContent('3')
    expect(screen.getByRole('tab', { name: /Proposals/ })).toHaveTextContent('1')
  })

  it('says a message is about an older head', async () => {
    open(STALE_FINDING_KEY)
    const list = await messages()
    const first = itemsOf(list)[0]
    expect(first.querySelector('.thr-other-head')).toHaveTextContent(
      'at 9f8e7d6 (not the current head)',
    )
  })

  it('says a full thread is read-only and offers no composer, its proposals still decided (T6-7)', async () => {
    configure({ full: true })
    open()
    await messages()
    expect(screen.getByText(/^This thread is read-only/)).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Send' })).toBeNull()
    // The app's accept and reject have no thread-size rule
    const card = screen.getAllByRole('article', { name: /severity Warning → Nit/ })[0]
    expect(within(card).getByRole('button', { name: 'Accept' })).toBeEnabled()
    expect(within(card).getByRole('button', { name: 'Reject…' })).toBeEnabled()
  })

  it('keeps Reject when edits are blocked, and says why Accept is off (T6-7)', async () => {
    renderWithClient(
      <WithFindings pr={PR}>
        {(findings) => (
          <FindingDetail
            pr={PR}
            finding={findings.find((f) => f.key === THREAD_FINDING_KEY)!}
            onBack={() => {}}
            blocked="The review file is being written by an export"
          />
        )}
      </WithFindings>,
    )
    await messages()
    const card = screen.getAllByRole('article', { name: /severity Warning → Nit/ })[0]
    expect(within(card).queryByRole('button', { name: 'Accept' })).toBeNull()
    expect(card).toHaveTextContent('The review file is being written by an export')
    fireEvent.click(within(card).getByRole('button', { name: 'Reject…' }))
    fireEvent.click(within(card).getByRole('button', { name: 'Reject' }))
    await waitFor(() => expect(lastMutation().path).toMatch(/\/reject$/))
  })
})

describe('the composer', () => {
  it('Send posts and asks the agent: the reply runs with its figures, then lands with its proposal', async () => {
    open()
    await messages()
    await pasteInto('Message to the agent', 'Do all callers pass the filter?')
    fireEvent.click(screen.getByRole('button', { name: 'Add context' }))
    fireEvent.change(screen.getByLabelText(/^Attached context/), {
      target: { value: 'a log line' },
    })
    fireEvent.click(button('Send'))

    const running = await screen.findByRole('listitem', { name: 'The agent is replying' })
    expect(lastMutation()).toMatchObject({
      method: 'POST',
      path: `/api/findings/${THREAD_FINDING_KEY}/thread/messages`,
      body: { text: 'Do all callers pass the filter?', context: 'a log line', ask: true },
    })
    expect(lastMutation().token).toMatch(/^mock-session-token-/)
    expect(within(running).getByRole('link', { name: 'Live trace' })).toHaveAttribute(
      'href',
      expect.stringMatching(/^\/jobs\//),
    )
    // Turns and cost from the job's stream
    const stream = FakeEventSource.instances.at(-1)!
    expect(stream.url).toMatch(/\/api\/jobs\/.+\/events$/)
    stream.emit('job-event', {
      job: 'x',
      sequence: 1,
      at: '2026-12-11T10:00:00Z',
      type: 'usage',
      summary: 'turn 2',
      detail: { kind: 'USAGE', turn: 2, costUsd: 0.06 },
    })
    expect(running).toHaveTextContent(/2 turns/)
    expect(running).toHaveTextContent('$0.06')
    // Send is held while it runs, a note still posts
    expect(screen.getByText('The agent is replying. A note still posts.')).toBeInTheDocument()

    // The thread is read again until the job ends: the reply and its proposal land
    await waitFor(() =>
      expect(screen.queryByRole('listitem', { name: 'The agent is replying' })).toBeNull(),
    )
    const list = await messages()
    const reply = itemsOf(list).at(-1)!
    expect(reply).toHaveTextContent('The other callers reach')
    expect(await within(list).findByRole('article', { name: /Proposal: text: What/ })).toBeTruthy()
    expect(screen.getByRole('tab', { name: /Proposals/ })).toHaveTextContent('2')
  })

  it('Note posts without asking', async () => {
    open()
    await messages()
    await pasteInto('Message to the agent', 'Checked with Ana: the filter is global.')
    fireEvent.click(button('Note'))
    await waitFor(() => expect(lastMutation()?.body).toMatchObject({ ask: false }))
    expect(lastMutation().body).toEqual({
      text: 'Checked with Ana: the filter is global.',
      ask: false,
    })
    const list = await messages()
    await within(list).findByText('Checked with Ana: the filter is global.')
    expect(screen.queryByRole('listitem', { name: 'The agent is replying' })).toBeNull()
  })

  it('⌘Enter sends and ⌥⌘Enter posts a note, from the editor', async () => {
    open()
    await messages()
    const mac = /Mac|iPhone|iPad/.test(navigator.platform)
    const content = await pasteInto('Message to the agent', 'A note.')
    fireEvent.keyDown(content, { key: 'Enter', metaKey: mac, ctrlKey: !mac, altKey: true })
    await waitFor(() => expect(lastMutation()?.body).toMatchObject({ text: 'A note.', ask: false }))
    await waitFor(() => expect(content.textContent).not.toContain('A note.'))

    await pasteInto('Message to the agent', 'A question?')
    fireEvent.keyDown(content, { key: 'Enter', metaKey: mac, ctrlKey: !mac })
    await waitFor(() =>
      expect(lastMutation()?.body).toMatchObject({ text: 'A question?', ask: true }),
    )
  })

  const refusals: AskRefusal[] = [
    'ASK_RUNNING',
    'ASK_QUEUE_FULL',
    'BUDGET_EXHAUSTED',
    'PREFLIGHT_NOT_PASSED',
    'THREAD_FULL',
  ]
  for (const code of refusals) {
    it(`a ${code} refusal is said in words, keeps the text, and holds Send`, async () => {
      configure({ refuse: code })
      open()
      await messages()
      const content = await pasteInto('Message to the agent', 'Why?')
      fireEvent.click(button('Send'))
      expect(await screen.findByText(POST_REFUSALS[code])).toBeInTheDocument()
      expect(content.textContent).toBe('Why?')
      expect(button('Send')).toBeDisabled()
      if (code === 'THREAD_FULL') {
        expect(button('Note')).toBeDisabled()
      } else {
        // A note still posts, and Try again lets Send ask once more
        expect(button('Note')).toBeEnabled()
        fireEvent.click(button('Try again'))
        expect(button('Send')).toBeEnabled()
      }
    })
  }

  it('holds Send with the reason when nothing remains under the cap, and shows what remains', async () => {
    configure({ remainingUsd: 0 })
    open()
    await messages()
    await pasteInto('Message to the agent', 'Hello')
    expect(screen.getByText(POST_REFUSALS.BUDGET_EXHAUSTED)).toBeInTheDocument()
    expect(button('Send')).toBeDisabled()
    expect(button('Note')).toBeEnabled()
    expect(screen.getByText(/\$0\.00 left · medium effort · up to \$2\.00 a reply/)).toBeTruthy()
  })

  it('checks the limits before sending: nothing goes out over them', async () => {
    open()
    await messages()
    await pasteInto('Message to the agent', 'x'.repeat(4001))
    expect(await screen.findByText('The message is 1 character over 4000.')).toBeInTheDocument()
    expect(button('Send')).toBeDisabled()
    expect(button('Note')).toBeDisabled()
    expect(mutations()).toEqual([])
  })

  it('cancels a running reply', async () => {
    configure({ running: true, runningReads: 1000 })
    open()
    const running = await screen.findByRole('listitem', { name: 'The agent is replying' })
    fireEvent.click(within(running).getByRole('button', { name: 'Cancel' }))
    await screen.findByText('The reply was cancelled (ASK_CANCELLED).')
    expect(lastMutation().path).toMatch(/^\/api\/jobs\/.+\/cancel$/)
    expect(lastMutation().token).toMatch(/^mock-session-token-/)
  })
})

describe('proposals', () => {
  it('Accept turns the proposal into a pending edit, with the session token', async () => {
    open()
    const card = await screen.findByRole('article', { name: 'Proposal: severity Warning → Nit' })
    expect(within(card).getByText('Proposed by the agent:')).toBeInTheDocument()
    fireEvent.click(within(card).getByRole('button', { name: 'Accept' }))
    await screen.findByText('Accepted, pending export: severity Warning → Nit')
    expect(lastMutation()).toMatchObject({
      method: 'POST',
      path: '/api/edits/01JF5Q7A000000000000000ED1/accept',
      body: { confirmStale: false },
    })
    expect(lastMutation().token).toMatch(/^mock-session-token-/)
    expect(screen.getByRole('tab', { name: /Proposals/ })).toHaveTextContent('0')
  })

  it('a stale proposal asks first, naming what changed, then accepts with confirmStale', async () => {
    open(STALE_FINDING_KEY)
    const card = await screen.findByRole('article', { name: /Proposal: text: What/ })
    expect(within(card).getByRole('note')).toHaveTextContent(
      'The finding changed since this was proposed.',
    )
    fireEvent.click(within(card).getByRole('button', { name: 'Accept…' }))
    const dialog = await screen.findByRole('dialog', { name: "Accept the agent's proposal?" })
    expect(within(dialog).getByRole('list', { name: 'What changed since' })).toHaveTextContent(
      'the title changed from "Name the constant" to "Name the retry constant"',
    )
    expect(mutations()).toEqual([])
    fireEvent.click(within(dialog).getByRole('button', { name: 'Accept anyway' }))
    await waitFor(() => expect(lastMutation()?.body).toEqual({ confirmStale: true }))
    await screen.findByText(/^Accepted, pending export: text: What/)
  })

  it('a proposal that changed in the app meanwhile (PROPOSAL_STALE) asks before accepting again', async () => {
    // Two MSW servers run in one process: a request may reach the resolver twice under one id
    const calls = new Set<string>()
    const bodies = new Map<string, { confirmStale?: boolean }>()
    server.use(
      http.post('/api/edits/:id/accept', async ({ request, requestId }) => {
        calls.add(requestId)
        const body = bodies.get(requestId) ?? ((await request.json()) as { confirmStale?: boolean })
        bodies.set(requestId, body)
        if (!body.confirmStale) {
          return HttpResponse.json(
            {
              status: 409,
              title: 'Conflict',
              code: 'PROPOSAL_STALE',
              errors: ['A pending severity edit came since'],
            },
            { status: 409, headers: { 'Content-Type': 'application/problem+json' } },
          )
        }
        return undefined
      }),
    )
    open()
    const card = await screen.findByRole('article', { name: /severity Warning → Nit/ })
    fireEvent.click(within(card).getByRole('button', { name: 'Accept' }))
    const dialog = await screen.findByRole('dialog', { name: "Accept the agent's proposal?" })
    expect(dialog).toHaveTextContent('A pending severity edit came since')
    fireEvent.click(within(dialog).getByRole('button', { name: 'Accept anyway' }))
    await screen.findByText('Accepted, pending export: severity Warning → Nit')
    expect(calls.size).toBe(2)
  })

  it('accepting a proposal that replaces your pending edit of its kind names it first', async () => {
    configure({ pendingSeverity: true })
    open()
    const card = await screen.findByRole('article', { name: /severity Warning → Nit/ })
    expect(card).toHaveTextContent('Accepting replaces your pending edit: Severity to SUGGESTION.')
    fireEvent.click(within(card).getByRole('button', { name: 'Accept' }))
    const dialog = await screen.findByRole('dialog', { name: "Accept the agent's proposal?" })
    expect(dialog).toHaveTextContent('It replaces your pending edit: Severity to SUGGESTION.')
    fireEvent.click(within(dialog).getByRole('button', { name: 'Accept' }))
    await waitFor(() => expect(lastMutation()?.body).toEqual({ confirmStale: false }))
    await screen.findByText('Accepted, pending export: severity Warning → Nit')
  })

  it('Reject sends the reason, with the session token', async () => {
    open()
    const card = await screen.findByRole('article', { name: /severity Warning → Nit/ })
    fireEvent.click(within(card).getByRole('button', { name: 'Reject…' }))
    const form = within(card).getByRole('form', { name: 'Reject the proposal' })
    fireEvent.change(within(form).getByLabelText('Reason (optional)'), {
      target: { value: 'The filter can be bypassed by the batch job' },
    })
    fireEvent.click(within(form).getByRole('button', { name: 'Reject' }))
    await screen.findByText(/^Rejected: Severity to NIT/)
    expect(lastMutation()).toMatchObject({
      path: '/api/edits/01JF5Q7A000000000000000ED1/reject',
      body: { reason: 'The filter can be bypassed by the batch job' },
    })
    expect(lastMutation().token).toMatch(/^mock-session-token-/)
    expect(screen.getByText(/The filter can be bypassed by the batch job/)).toBeInTheDocument()
  })

  it('Reject without a reason sends none', async () => {
    open()
    const card = await screen.findByRole('article', { name: /severity Warning → Nit/ })
    fireEvent.click(within(card).getByRole('button', { name: 'Reject…' }))
    fireEvent.click(within(card).getByRole('button', { name: 'Reject' }))
    await screen.findByText(/^Rejected: Severity to NIT/)
    expect(lastMutation().body).toEqual({})
  })

  it('says when a proposal was decided elsewhere', async () => {
    server.use(
      http.post('/api/edits/:id/accept', () =>
        HttpResponse.json(
          { status: 409, title: 'Conflict', code: 'PROPOSAL_DECIDED' },
          { status: 409, headers: { 'Content-Type': 'application/problem+json' } },
        ),
      ),
    )
    open()
    const card = await screen.findByRole('article', { name: /severity Warning → Nit/ })
    fireEvent.click(within(card).getByRole('button', { name: 'Accept' }))
    expect(await within(card).findByRole('alert')).toHaveTextContent('already decided')
  })

  it('the Proposals tab lists the cards and goes to the reply that made one', async () => {
    open()
    await messages()
    fireEvent.click(screen.getByRole('tab', { name: /Proposals/ }))
    const list = screen.getByRole('list', { name: 'Proposals waiting' })
    const card = within(list).getByRole('article', { name: /severity Warning → Nit/ })
    fireEvent.click(within(card).getByRole('button', { name: "From the agent's reply" }))
    const reply = await waitFor(() => {
      const found = document.getElementById('thr-msg-01JF5Q7A000000000000000MS2')
      if (!found) throw new Error('not shown')
      return found
    })
    expect(reply).toHaveAttribute('data-focused', 'true')
    expect(screen.getByRole('tab', { name: /Thread/ })).toHaveAttribute('aria-selected', 'true')
  })

  it('evidence anchors and the header anchor are code references, opened by the one resolver', async () => {
    const opened: unknown[] = []
    const resolver: CodeRefResolver = {
      resolve: (ref) => ({ state: 'current', at: ref }),
      lookup: async (ref) => ({ state: 'current', at: ref }),
      href: (ref) => `/prs/${PR}?ref=${formatCodeRef(ref)}`,
      codeScreenHref: () => undefined,
      eager: false,
      open: async (ref, options) => {
        opened.push({ path: ref.path, lines: ref.lines, ...options })
        return { state: 'current', at: ref }
      },
    }
    renderWithClient(
      <CodeRefResolverContext.Provider value={resolver}>
        <WithFindings pr={PR}>
          {(findings) => (
            <FindingDetail
              pr={PR}
              finding={findings.find((f) => f.key === STALE_FINDING_KEY)!}
              onBack={() => {}}
            />
          )}
        </WithFindings>
      </CodeRefResolverContext.Provider>,
    )
    const card = await screen.findByRole('article', { name: /Proposal: text/ })
    const evidence = within(card).getByRole('list', { name: 'Evidence' })
    const link = within(evidence).getByRole('link', { name: 'Anchor: Backoff.java:3-9' })
    expect(link.getAttribute('href')).toContain('?ref=skeptic:')
    fireEvent.click(link)
    // Not one of the finding's own anchors: no zone, its lines are revealed (T6-4)
    expect(opened).toEqual([{ path: 'polymon/jobs/Backoff.java', lines: { start: 3, end: 9 } }])
    fireEvent.click(screen.getByRole('link', { name: 'Anchor: Retrier.java:12-14' }))
    expect(opened[1]).toEqual({
      path: 'polymon/jobs/Retrier.java',
      lines: { start: 12, end: 14 },
      zone: `finding:${STALE_FINDING_KEY}:0`,
    })
  })
})
