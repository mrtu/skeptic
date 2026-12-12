// User-written graph notes (REF-5, Q6): the scope, the checks before sending, the side a note is written at, the
// form, and who a note is marked as written by
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import { afterAll, afterEach, beforeAll, describe, expect, it, vi } from 'vitest'
import { forgetSessionToken } from '../../api/client'
import { annotationHandlers, resetUserNotes } from '../../mocks/annotations'
import { DIFF_MOCK_BASE, DIFF_MOCK_HEAD, DIFF_MOCK_PR } from '../../mocks/diff'
import { FLOW } from '../../mocks/flow'
import { metaHandlers } from '../../mocks/meta'
import { sessionHandlers } from '../../mocks/session'
import { TooltipProvider } from '../../ui'
import { AddNote, AddNoteForm } from './AddNoteForm'
import { annotationKeys } from './api'
import { NoteScopeContext, noteErrors, noteSide, prOfLocation, type NoteTarget } from './notes'
import { kindSpec } from './registry'
import { SourceMark } from './renderers'
import { annotation, symbolTarget } from './testing'

const posted: unknown[] = []
const server = setupServer(
  http.post('/api/prs/:n/graph-notes', async ({ request }) => {
    posted.push(await request.clone().json())
    return undefined
  }),
  ...annotationHandlers,
  ...sessionHandlers,
  ...metaHandlers,
)
beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
afterEach(() => {
  server.resetHandlers()
  resetUserNotes()
  posted.length = 0
  forgetSessionToken()
})
afterAll(() => server.close())

function renderWith(
  node: React.ReactNode,
  client = new QueryClient(),
  pr: number | null = DIFF_MOCK_PR,
) {
  return render(
    <QueryClientProvider client={client}>
      <TooltipProvider>
        <NoteScopeContext.Provider value={pr === null ? undefined : { pr }}>
          {node}
        </NoteScopeContext.Provider>
      </TooltipProvider>
    </QueryClientProvider>,
  )
}

describe('prOfLocation', () => {
  it('reads the PR from the workspace path, else from a pr search parameter', () => {
    expect(prOfLocation({ pathname: '/prs/18340', search: '' })).toBe(18340)
    expect(prOfLocation({ pathname: '/prs/18340/x', search: '?pr=7' })).toBe(18340)
    expect(prOfLocation({ pathname: '/code/abc/a.java', search: '?pr=18340&base=x' })).toBe(18340)
    expect(prOfLocation({ pathname: '/flow/abc', search: '?symbol=a&pr=12' })).toBe(12)
  })

  it('reads nothing that is not a plain positive number', () => {
    expect(prOfLocation({ pathname: '/code/abc/a.java', search: '' })).toBeUndefined()
    expect(prOfLocation({ pathname: '/prsx/1', search: '?pr=0' })).toBeUndefined()
    expect(prOfLocation({ pathname: '/', search: '?pr=1e3' })).toBeUndefined()
    expect(prOfLocation({ pathname: '/', search: '?pr=-4' })).toBeUndefined()
    expect(prOfLocation({ pathname: '/', search: '?pr=1234567890' })).toBeUndefined()
  })
})

describe('noteErrors', () => {
  it('takes one line of 1 to 300 characters', () => {
    expect(noteErrors('when x is true')).toEqual([])
    expect(noteErrors('  ')).toEqual(['Write the note.'])
    expect(noteErrors('x'.repeat(300))).toEqual([])
    expect(noteErrors('x'.repeat(301))).toEqual(['The note is over 300 characters.'])
    expect(noteErrors('a\nb')).toEqual(['The note is one line, with no line breaks.'])
    // Characters, not UTF-16 units: 300 emoji is 300 characters
    expect(noteErrors('😀'.repeat(300))).toEqual([])
  })
})

describe('noteSide', () => {
  const page = (head: string, mergeBase: string) => ({
    pr: DIFF_MOCK_PR,
    head,
    mergeBase,
    items: [],
    sources: [],
    cut: {},
  })

  it("is HEAD at a held page's head, BASE at its merge-base, from either kind of held page", () => {
    const client = new QueryClient()
    client.setQueryData(annotationKeys.page(DIFF_MOCK_PR, DIFF_MOCK_HEAD), {
      page: page(DIFF_MOCK_HEAD, DIFF_MOCK_BASE),
    })
    expect(noteSide(client, DIFF_MOCK_PR, DIFF_MOCK_HEAD)).toEqual({
      commit: DIFF_MOCK_HEAD,
      side: 'HEAD',
    })
    expect(noteSide(client, DIFF_MOCK_PR, DIFF_MOCK_BASE)).toEqual({
      commit: DIFF_MOCK_BASE,
      side: 'BASE',
    })
    const files = new QueryClient()
    files.setQueryData(
      annotationKeys.file(DIFF_MOCK_PR, 'a.java'),
      page(DIFF_MOCK_HEAD, DIFF_MOCK_BASE),
    )
    expect(noteSide(files, DIFF_MOCK_PR, DIFF_MOCK_BASE).side).toBe('BASE')
  })

  it("is the position's own commit on the head side when no page of the PR is held", () => {
    const client = new QueryClient()
    client.setQueryData(annotationKeys.page(99, DIFF_MOCK_HEAD), {
      page: page(DIFF_MOCK_HEAD, DIFF_MOCK_BASE),
    })
    expect(noteSide(client, DIFF_MOCK_PR, DIFF_MOCK_BASE)).toEqual({
      commit: DIFF_MOCK_BASE,
      side: 'HEAD',
    })
  })
})

describe('AddNoteForm', () => {
  const method: NoteTarget = { symbol: FLOW.guard }

  it('says notes need a PR, and offers no form, outside one', () => {
    renderWith(
      <AddNoteForm sha={DIFF_MOCK_HEAD} target={method} onDone={() => {}} />,
      undefined,
      null,
    )
    expect(screen.getByRole('status').textContent).toMatch(/Notes belong to a PR/)
    expect(screen.queryByRole('form')).toBeNull()
  })

  it('checks the note before sending it, and sends nothing when it is wrong', async () => {
    renderWith(<AddNoteForm sha={DIFF_MOCK_HEAD} target={method} onDone={() => {}} />)
    const form = screen.getByRole('form', { name: /Add a note on OrgGuard.require/ })
    // Nothing said before the first try
    expect(within(form).queryByRole('alert')).toBeNull()
    fireEvent.click(within(form).getByRole('button', { name: 'Save note' }))
    expect(within(form).getByRole('alert').textContent).toBe('Write the note.')
    fireEvent.change(within(form).getByRole('textbox', { name: 'Note' }), {
      target: { value: 'x'.repeat(301) },
    })
    expect(within(form).getByText('301 / 300').className).toContain('ann-note-form-over')
    expect(within(form).getByRole('textbox', { name: 'Note' }).getAttribute('aria-invalid')).toBe(
      'true',
    )
    fireEvent.click(within(form).getByRole('button', { name: 'Save note' }))
    await new Promise((r) => setTimeout(r, 50))
    expect(posted).toEqual([])
  })

  it('sends the note at the side of the held page, and closes with its id', async () => {
    const client = new QueryClient()
    client.setQueryData(annotationKeys.page(DIFF_MOCK_PR, DIFF_MOCK_HEAD), {
      page: {
        pr: DIFF_MOCK_PR,
        head: DIFF_MOCK_HEAD,
        mergeBase: DIFF_MOCK_BASE,
        items: [],
        sources: [],
        cut: {},
      },
    })
    const onDone = vi.fn()
    renderWith(
      <AddNoteForm
        sha={DIFF_MOCK_BASE}
        target={{ caller: FLOW.save, callee: FLOW.guard, line: 3 }}
        onDone={onDone}
      />,
      client,
    )
    const form = screen.getByRole('form', {
      name: 'Add a note on ExperimentService.save(Experiment, OrgId) → OrgGuard.require(OrgId, Experiment)',
    })
    expect(within(form).getByText('On the call')).toBeTruthy()
    expect(within(form).getByText('line 3')).toBeTruthy()
    fireEvent.change(within(form).getByRole('combobox', { name: 'Kind of note' }), {
      target: { value: 'EFFECT' },
    })
    fireEvent.change(within(form).getByRole('textbox', { name: 'Note' }), {
      target: { value: 'writes the audit row' },
    })
    fireEvent.submit(form)
    await waitFor(() =>
      expect(onDone).toHaveBeenCalledWith(expect.stringMatching(/^graph-note:user-/)),
    )
    expect(posted[0]).toEqual({
      commit: DIFF_MOCK_BASE,
      side: 'BASE',
      target: { caller: FLOW.save, callee: FLOW.guard, line: 3 },
      note: 'EFFECT',
      text: 'writes the audit row',
    })
  })

  it('says why the app could not save it when the app has no such endpoint yet', async () => {
    server.use(http.post('/api/prs/:n/graph-notes', () => new HttpResponse(null, { status: 404 })))
    renderWith(<AddNoteForm sha={DIFF_MOCK_HEAD} target={method} onDone={() => {}} />)
    const form = screen.getByRole('form')
    fireEvent.change(within(form).getByRole('textbox', { name: 'Note' }), {
      target: { value: 'x' },
    })
    fireEvent.submit(form)
    expect((await within(form).findByRole('alert')).textContent).toBe(
      'This version of the app does not take notes yet.',
    )
  })

  it('cancels on Escape and on Cancel, sending nothing', () => {
    const onDone = vi.fn()
    renderWith(<AddNoteForm sha={DIFF_MOCK_HEAD} target={method} onDone={onDone} />)
    fireEvent.keyDown(screen.getByRole('textbox', { name: 'Note' }), { key: 'Escape' })
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }))
    expect(onDone.mock.calls).toEqual([[], []])
    expect(posted).toEqual([])
  })
})

describe('AddNote', () => {
  it('is nothing outside a PR, a button inside one, and the form once pressed', async () => {
    const { unmount } = renderWith(
      <AddNote sha={DIFF_MOCK_HEAD} target={{ symbol: FLOW.guard }} />,
      undefined,
      null,
    )
    expect(screen.queryByRole('button')).toBeNull()
    unmount()
    renderWith(<AddNote sha={DIFF_MOCK_HEAD} target={{ symbol: FLOW.guard }} />)
    fireEvent.click(
      await screen.findByRole('button', {
        name: 'Add a note on OrgGuard.require(OrgId, Experiment)',
      }),
    )
    expect(screen.getByRole('form')).toBeTruthy()
  })
})

describe('the user-graph-notes flag', () => {
  it('hides Add a note while /api/meta leaves the flag off, and shows it once it is on', async () => {
    // The app's meta first: annotationHandlers' meta (flag on) is taken away
    server.use(...metaHandlers)
    renderWith(<AddNote sha={DIFF_MOCK_HEAD} target={{ symbol: FLOW.guard }} />)
    await new Promise((r) => setTimeout(r, 50))
    expect(screen.queryByRole('button', { name: /Add a note/ })).toBeNull()
  })

  it('shows it with the flag on', async () => {
    renderWith(<AddNote sha={DIFF_MOCK_HEAD} target={{ symbol: FLOW.guard }} />)
    expect(await screen.findByRole('button', { name: /Add a note on OrgGuard/ })).toBeTruthy()
  })
})

describe('the registry and the marks', () => {
  it('draws graph and stage notes as labels in the Flow view, other kinds as chips, findings by their own chips', () => {
    expect(kindSpec('graph-note').flow).toBe('label')
    expect(kindSpec('stage-note').flow).toBe('label')
    expect(kindSpec('impacted-point').flow).toBe('chip')
    expect(kindSpec('overlay-flag').flow).toBe('chip')
    expect(kindSpec('hint').flow).toBe('chip')
    expect(kindSpec('finding').flow).toBe('off')
    expect(kindSpec('story-node').flow).toBe('off')
    expect(kindSpec('signal').flow).toBe('off')
    expect(kindSpec('a-new-kind').flow).toBe('chip')
  })

  it("marks the agent's notes with the Skeptic mark, the user's with the person, the others with neither", () => {
    const of = (source: string) =>
      annotation({ kind: 'graph-note', id: source, source, targets: [symbolTarget('a.B#c()')] })
    const { container, rerender } = renderWith(<SourceMark annotation={of('AGENT')} />)
    expect(screen.getByRole('img').getAttribute('aria-label')).toMatch(/^Written by the agent/)
    rerender(
      <QueryClientProvider client={new QueryClient()}>
        <TooltipProvider>
          <SourceMark annotation={of('USER')} />
        </TooltipProvider>
      </QueryClientProvider>,
    )
    expect(screen.getByRole('img').getAttribute('aria-label')).toBe('Written by you')
    rerender(
      <QueryClientProvider client={new QueryClient()}>
        <TooltipProvider>
          <SourceMark annotation={of('ANALYSIS')} />
        </TooltipProvider>
      </QueryClientProvider>,
    )
    expect(container.querySelector('[role="img"]')).toBeNull()
  })
})
