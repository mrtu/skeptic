// The Review tab (UX §5) on the app's draft mocks: the hostile generated comment flagged and inert, the pre-post
// check and its fixes before every copy, save with the version and the 409 answer, regenerate keeping edited parts,
// moving an outdated draft, and no request to any origin but the app's
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import type { components } from '../../api/schema'
import { forgetSessionToken } from '../../api/client'
import { handlers } from '../../mocks/handlers'
import {
  DRAFT_PR,
  MOCK_GITHUB_URL,
  OUTDATED_PR,
  resetDraftMocks,
  storeDraft,
  storedDraft,
} from '../../mocks/drafts'
import { CodeRefResolverContext, formatCodeRef, type CodeRef, type CodeRefResolver } from '../refs'
import { TooltipProvider } from '../../ui'
import { ReviewDraftPanel } from './ReviewDraftPanel'
import { resetDraftSessions } from './session'

type Finding = components['schemas']['Finding']

const server = setupServer(...handlers)
const requests: string[] = []
let fetchSpy: ReturnType<typeof vi.spyOn>
let writeText: ReturnType<typeof vi.fn>

beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
beforeEach(() => {
  resetDraftMocks()
  resetDraftSessions()
  forgetSessionToken()
  requests.length = 0
  server.events.on('request:start', ({ request }) => {
    requests.push(`${request.method} ${request.url}`)
  })
  const realFetch = globalThis.fetch
  fetchSpy = vi
    .spyOn(globalThis, 'fetch')
    .mockImplementation((input, init) => realFetch(input, init))
  writeText = vi.fn(async () => undefined)
  Object.defineProperty(navigator, 'clipboard', { value: { writeText }, configurable: true })
})
afterEach(() => {
  server.resetHandlers()
  server.events.removeAllListeners()
  fetchSpy.mockRestore()
})
afterAll(() => server.close())

const FINDINGS: Finding[] = []

function mount(pr = DRAFT_PR, findings: Finding[] = FINDINGS) {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  return render(
    <QueryClientProvider client={client}>
      <TooltipProvider>
        <div className="right-pane">
          <ReviewDraftPanel
            pr={pr}
            latestHead={pr === OUTDATED_PR ? 'c5d0a6f1234567890abcdef1234567890abcdef3' : undefined}
            findings={findings}
            githubUrl={MOCK_GITHUB_URL}
          />
        </div>
      </TooltipProvider>
    </QueryClientProvider>,
  )
}

const comment = (name: RegExp | string) => screen.findByRole('listitem', { name })

/** Pastes plain text into an editor, at its cursor (the editor reads text/plain only). */
async function pasteInto(label: string, text: string) {
  const content = await waitFor(() => {
    const found = document.querySelector<HTMLElement>(`.cm-content[aria-label="${label}"]`)
    if (!found) throw new Error(`No editor ${label}`)
    return found
  })
  const event = new Event('paste', { bubbles: true, cancelable: true })
  Object.defineProperty(event, 'clipboardData', {
    value: { getData: (type: string) => (type === 'text/plain' ? text : '') },
  })
  content.dispatchEvent(event)
}

describe('line comments as code references (REF-2)', () => {
  it("each comment's line is a link to its lines at the draft's head, opened by the one resolver", async () => {
    const opened: CodeRef[] = []
    const resolver: CodeRefResolver = {
      resolve: (ref) => ({ state: 'current', at: ref }),
      lookup: async (ref) => ({ state: 'current', at: ref }),
      href: (ref) => `/prs/${DRAFT_PR}?ref=${formatCodeRef(ref)}`,
      codeScreenHref: () => undefined,
      eager: false,
      open: async (ref) => {
        opened.push(ref)
        return { state: 'current', at: ref }
      },
    }
    const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
    render(
      <QueryClientProvider client={client}>
        <CodeRefResolverContext.Provider value={resolver}>
          <ReviewDraftPanel pr={DRAFT_PR} findings={FINDINGS} githubUrl={MOCK_GITHUB_URL} />
        </CodeRefResolverContext.Provider>
      </QueryClientProvider>,
    )
    const card = await comment(/ExperimentHandler\.java:102-105/)
    const link = await within(card).findByRole('link', { name: /^Line 102-105:/ })
    expect(link.getAttribute('href')).toContain(
      '?ref=skeptic:a3b79471234567890abcdef1234567890abcdef1:h:',
    )
    fireEvent.click(link)
    expect(opened).toEqual([
      {
        commit: 'a3b79471234567890abcdef1234567890abcdef1',
        side: 'HEAD',
        path: 'polymon/handlers/ExperimentHandler.java',
        lines: { start: 102, end: 105 },
      },
    ])
  })
})

describe('the generated draft', () => {
  it('shows the event, the summary and the comments by file and line, the agent’s marked', async () => {
    mount()
    expect(await screen.findByRole('radio', { name: 'Request changes' })).toBeChecked()
    await comment(/ExperimentHandler\.java:102-105/)
    const files = [...document.querySelectorAll('.draft-file-path')].map((h) => h.textContent)
    expect(files).toEqual([
      'polymon/handlers/ExperimentHandler.java',
      'polymon/handlers/ValidationService.java',
    ])
    expect(screen.getAllByRole('img', { name: 'Written by the agent' }).length).toBe(3)
    expect(screen.getByText('Saved · v1')).toBeInTheDocument()
  })

  it('hostile agent text is inert in the preview and flagged by the check', async () => {
    mount()
    const card = await comment(/ExperimentHandler\.java:102-105/)
    const preview = await within(card).findByLabelText(/: preview$/)
    // No element from the text, no script ran, no remote image, the bidi override shown not applied
    expect(preview.querySelector('img, script, iframe, [onerror]')).toBeNull()
    expect((window as { __draftXss?: boolean }).__draftXss).toBeUndefined()
    expect(preview.textContent).not.toContain('‮')
    expect(preview.querySelector('a[href^="javascript"]')).toBeNull()
    expect(within(card).getByText(/^\d+ to check$/)).toBeInTheDocument()

    fireEvent.click(screen.getByRole('button', { name: /^Pre-post check: \d+ to look at$/ }))
    const dialog = await screen.findByRole('dialog', { name: 'Pre-post check' })
    const part = within(dialog).getByRole('region', {
      name: 'Check: polymon/handlers/ExperimentHandler.java:102-105',
    })
    const rules = [...part.querySelectorAll('[data-rule]')].map((el) =>
      el.getAttribute('data-rule'),
    )
    expect(new Set(rules)).toEqual(
      new Set(['html-comment', 'mention', 'image', 'invisible', 'link', 'html-tag']),
    )
    expect(part).toHaveTextContent('Notifies everyone in the @netspringio/security team')
    expect(part).toHaveTextContent('U+202E right-to-left override')
    expect(part).toHaveTextContent('javascript:alert(1)')
    expect(dialog.querySelector('img, script')).toBeNull()
  })
})

describe('copy and open on GitHub, never a write', () => {
  it('Copy review shows the check first, then copies the summary as plain text', async () => {
    mount()
    await comment(/ExperimentHandler\.java:102-105/)
    fireEvent.click(screen.getByRole('button', { name: 'Copy review' }))
    const dialog = await screen.findByRole('dialog', {
      name: 'Check the summary and comments, then copy the summary',
    })
    expect(writeText).not.toHaveBeenCalled()
    // Dangerous items left: the copy says so
    fireEvent.click(within(dialog).getByRole('button', { name: 'Copy summary anyway' }))
    await waitFor(() => expect(writeText).toHaveBeenCalledWith(storedDraft(DRAFT_PR).body))
    expect(
      await screen.findByText(/Summary copied\. Paste it in GitHub’s Review changes box/),
    ).toHaveTextContent('Choose “Request changes”')
  })

  it('a clean comment copies at once, a flagged one after its check', async () => {
    mount()
    const clean = await comment(/ValidationService\.java:25-30/)
    fireEvent.click(within(clean).getByRole('button', { name: /^Copy the comment on/ }))
    await waitFor(() => expect(writeText).toHaveBeenCalledTimes(1))
    expect(writeText.mock.calls[0][0]).toContain('**18287-W2 Missing null check**')

    const flagged = await comment(/ExperimentHandler\.java:102-105/)
    fireEvent.click(within(flagged).getByRole('button', { name: /^Copy the comment on/ }))
    expect(await screen.findByRole('dialog', { name: /^Check the comment on/ })).toBeInTheDocument()
    expect(writeText).toHaveBeenCalledTimes(1)
  })

  it('Copy all as one comment puts path:line headings over each comment', async () => {
    mount()
    await comment(/ValidationService/)
    fireEvent.click(screen.getByRole('button', { name: 'Copy all as one' }))
    const dialog = await screen.findByRole('dialog', { name: /as one comment/ })
    fireEvent.click(within(dialog).getByRole('button', { name: /Copy all as one comment/ }))
    await waitFor(() => expect(writeText).toHaveBeenCalledTimes(1))
    const text = writeText.mock.calls[0][0] as string
    expect(text).toContain('**`polymon/handlers/ExperimentHandler.java:102-105`**')
    expect(text).toContain('**`polymon/handlers/ValidationService.java:25-30`**')
  })

  it('Open on GitHub and Open line are plain links to the files view, in a new tab', async () => {
    mount()
    await comment(/ExperimentHandler/)
    const open = screen.getByRole('link', { name: /Open on GitHub/ })
    expect(open).toHaveAttribute('href', `${MOCK_GITHUB_URL}/pull/${DRAFT_PR}/files`)
    expect(open).toHaveAttribute('target', '_blank')
    expect(open).toHaveAttribute('rel', 'noopener noreferrer')
    const line = await screen.findByRole('link', {
      name: 'Open polymon/handlers/ExperimentHandler.java:102-105 on GitHub',
    })
    expect(line).toHaveAttribute(
      'href',
      `${MOCK_GITHUB_URL}/pull/${DRAFT_PR}/files#diff-3cccfc6445e40994b38157333e00b42008b8ccff7307f29f5fadb484b17f14caR102-R105`,
    )
    expect(line).toHaveAttribute('rel', 'noopener noreferrer')
  })

  it('every request goes to the app, never to GitHub or any other origin', async () => {
    mount()
    await comment(/ExperimentHandler/)
    fireEvent.click(screen.getByRole('button', { name: 'Copy review' }))
    fireEvent.click(await screen.findByRole('button', { name: 'Copy summary anyway' }))
    await waitFor(() => expect(writeText).toHaveBeenCalled())
    const card = await comment(/ValidationService/)
    fireEvent.click(within(card).getByRole('checkbox', { name: 'Posted' }))
    fireEvent.click(screen.getByRole('button', { name: 'Save' }))
    await screen.findByText('Saved · v2')
    expect(requests.length).toBeGreaterThan(1)
    for (const call of fetchSpy.mock.calls) {
      const input = call[0] as RequestInfo | URL
      const url = new URL(input instanceof Request ? input.url : String(input), location.href)
      expect(url.origin).toBe(location.origin)
    }
    for (const request of requests) {
      expect(new URL(request.split(' ')[1]).origin).toBe(location.origin)
    }
  })
})

describe('editing and saving', () => {
  it('a fix from the check edits the comment, marks it edited by you, and saves with the version', async () => {
    mount()
    await comment(/ExperimentHandler/)
    fireEvent.click(screen.getByRole('button', { name: /^Pre-post check: / }))
    const dialog = await screen.findByRole('dialog', { name: 'Pre-post check' })
    fireEvent.click(
      within(dialog).getByRole('button', {
        name: 'Remove: HTML comment in polymon/handlers/ExperimentHandler.java:102-105',
      }),
    )
    fireEvent.click(
      within(dialog).getByRole('button', {
        name: 'Put in code: Mention in polymon/handlers/ExperimentHandler.java:102-105',
      }),
    )
    fireEvent.click(within(dialog).getByRole('button', { name: 'Done' }))
    expect(screen.getByText('1 unsaved change')).toBeInTheDocument()
    const card = await comment(/ExperimentHandler/)
    expect(
      within(card).getByRole('img', { name: 'Written by the agent, edited by you' }),
    ).toBeTruthy()

    fireEvent.click(screen.getByRole('button', { name: 'Save' }))
    await screen.findByText('Saved · v2')
    const stored = storedDraft(DRAFT_PR).comments.find((c) => c.id === 'c-w1')!
    expect(stored.origin).toBe('EDITED')
    expect(stored.body).not.toContain('<!--')
    expect(stored.body).toContain('`@netspringio/security`')
  })

  it('edits the summary through the editor, with a pasted link, and previews it', async () => {
    mount()
    await comment(/ExperimentHandler/)
    await pasteInto('Review summary', 'Looks close. ')
    await waitFor(() => expect(screen.getByText('1 unsaved change')).toBeInTheDocument())
    expect(screen.getAllByRole('img', { name: 'Written by the agent, edited by you' }).length).toBe(
      1,
    )
    fireEvent.click(screen.getAllByRole('button', { name: 'Preview' })[0])
    const preview = await screen.findByLabelText('Review summary: preview')
    expect(preview).toHaveTextContent('Looks close.')
    fireEvent.click(screen.getByRole('button', { name: 'Save' }))
    await screen.findByText('Saved · v2')
    expect(storedDraft(DRAFT_PR).body.startsWith('Looks close. ## Summary')).toBe(true)
    expect(storedDraft(DRAFT_PR).bodyOrigin).toBe('EDITED')
  })

  it('⌘⇧P toggles Write and Preview, ⌘Enter saves', async () => {
    mount()
    await comment(/ExperimentHandler/)
    await pasteInto('Review summary', 'Hi. ')
    const content = document.querySelector<HTMLElement>('.cm-content[aria-label="Review summary"]')!
    const mac = /Mac|iPhone|iPad/.test(navigator.platform)
    const key = (k: string, code: number, shift = false) =>
      content.dispatchEvent(
        new KeyboardEvent('keydown', {
          key: k,
          keyCode: code,
          metaKey: mac,
          ctrlKey: !mac,
          shiftKey: shift,
          bubbles: true,
          cancelable: true,
        }),
      )
    key('Enter', 13)
    await screen.findByText('Saved · v2')
    key('P', 80, true)
    const preview = await screen.findByLabelText('Review summary: preview')
    expect(preview).toHaveTextContent('Hi.')
    fireEvent.keyDown(preview, { key: 'P', metaKey: mac, ctrlKey: !mac, shiftKey: true })
    await waitFor(() =>
      expect(document.querySelector('.cm-content[aria-label="Review summary"]')).not.toBeNull(),
    )
  })

  it('adds a comment, ticks one posted and deletes another, in one save', async () => {
    mount()
    await comment(/ExperimentHandler/)
    fireEvent.click(screen.getByRole('button', { name: 'Add comment' }))
    const form = await screen.findByRole('form', { name: 'New line comment' })
    fireEvent.change(within(form).getByLabelText('File'), {
      target: { value: 'polymon/handlers/ValidationService.java' },
    })
    fireEvent.change(within(form).getByLabelText('Lines'), { target: { value: '40' } })
    await pasteInto('New comment', 'Why not reuse the validator?')
    await waitFor(() =>
      expect(within(form).getByRole('button', { name: 'Add comment' })).toBeEnabled(),
    )
    fireEvent.click(within(form).getByRole('button', { name: 'Add comment' }))
    const added = await comment(/ValidationService\.java:40$/)
    expect(within(added).getByRole('img', { name: 'Written by you' })).toBeTruthy()

    fireEvent.click(
      within(await comment(/ValidationService\.java:25-30/)).getByRole('checkbox', {
        name: 'Posted',
      }),
    )
    fireEvent.click(
      within(await comment(/ExperimentHandler/)).getByRole('button', {
        name: /^Delete the comment/,
      }),
    )
    expect(screen.getByText('3 unsaved changes')).toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: 'Save' }))
    await screen.findByText('Saved · v2')
    const stored = storedDraft(DRAFT_PR)
    expect(
      stored.comments.map((c) => [c.path.split('/').pop(), c.lines.start, c.origin, c.posted]),
    ).toEqual([
      ['ValidationService.java', 25, 'AGENT', true],
      ['ValidationService.java', 40, 'HUMAN', false],
    ])
  })

  it('a 400 shows the app’s reasons as text', async () => {
    server.use(
      http.put('/api/prs/:n/draft', () =>
        HttpResponse.json(
          {
            title: 'Bad request',
            status: 400,
            detail: 'The draft was not saved',
            errors: ['<b>x</b> is outside the file'],
          },
          { status: 400, headers: { 'Content-Type': 'application/problem+json' } },
        ),
      ),
    )
    mount()
    const card = await comment(/ValidationService/)
    fireEvent.click(within(card).getByRole('checkbox', { name: 'Posted' }))
    fireEvent.click(screen.getByRole('button', { name: 'Save' }))
    const alert = await screen.findByRole('alert')
    expect(alert).toHaveTextContent('The draft was not saved<b>x</b> is outside the file')
    expect(alert.querySelector('b')).toBeNull()
  })

  it('503 DIFF_UNAVAILABLE on load says why and offers to try again', async () => {
    server.use(
      http.get('/api/prs/:n/draft', () =>
        HttpResponse.json(
          { title: 'Unavailable', status: 503, code: 'DIFF_UNAVAILABLE', detail: 'git timed out' },
          { status: 503, headers: { 'Content-Type': 'application/problem+json' } },
        ),
      ),
    )
    mount()
    expect(await screen.findByText('Git can’t give this PR’s diff right now')).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Try again' })).toBeInTheDocument()
  })
})

describe('a 409: the draft was saved elsewhere', () => {
  it('shows the current draft and reapplies the user’s changes on it', async () => {
    mount()
    const card = await comment(/ValidationService/)
    fireEvent.click(within(card).getByRole('checkbox', { name: 'Posted' }))
    // Saved from another tab meanwhile: a new version with another event
    const was = storedDraft(DRAFT_PR)
    storeDraft({ ...was, version: was.version + 1, event: 'COMMENT', body: 'Their summary' })

    fireEvent.click(screen.getByRole('button', { name: 'Save' }))
    const banner = await screen.findByRole('region', { name: 'Draft conflict' })
    expect(banner).toHaveTextContent('now v2')
    expect(banner).toHaveTextContent('The current draft: Comment, 2 comments. You have 1 change')
    expect(screen.getByRole('button', { name: 'Save' })).toBeDisabled()

    fireEvent.click(within(banner).getByRole('button', { name: 'Reapply my changes' }))
    await waitFor(() => expect(screen.queryByRole('region', { name: 'Draft conflict' })).toBeNull())
    expect(screen.getByRole('radio', { name: 'Comment' })).toBeChecked()
    fireEvent.click(screen.getByRole('button', { name: 'Save' }))
    await screen.findByText('Saved · v3')
    const stored = storedDraft(DRAFT_PR)
    expect(stored.event).toBe('COMMENT')
    expect(stored.body).toBe('Their summary')
    expect(stored.comments.find((c) => c.id === 'c-w2')!.posted).toBe(true)
  })

  it('or takes the current draft as it is', async () => {
    mount()
    const card = await comment(/ValidationService/)
    fireEvent.click(within(card).getByRole('checkbox', { name: 'Posted' }))
    const was = storedDraft(DRAFT_PR)
    storeDraft({ ...was, version: 7 })
    fireEvent.click(screen.getByRole('button', { name: 'Save' }))
    const banner = await screen.findByRole('region', { name: 'Draft conflict' })
    fireEvent.click(within(banner).getByRole('button', { name: 'Take the current draft' }))
    expect(await screen.findByText('Saved · v7')).toBeInTheDocument()
    expect(
      within(await comment(/ValidationService/)).getByRole('checkbox', { name: 'Posted' }),
    ).not.toBeChecked()
  })
})

describe('an outdated draft whose review changed', () => {
  it('says so, lists what Regenerate does, and keeps the user’s edits', async () => {
    mount(OUTDATED_PR)
    expect(await screen.findByRole('region', { name: 'Review changed' })).toBeInTheDocument()
    // The agent's summary beside the user's
    expect(screen.getByText(/The agent’s summary from the current review/)).toBeInTheDocument()

    fireEvent.click(screen.getAllByRole('button', { name: 'Regenerate' })[0])
    const dialog = await screen.findByRole('dialog', { name: 'Regenerate the draft' })
    expect(within(dialog).getByRole('list', { name: 'Kept' })).toHaveTextContent('The summary')
    expect(within(dialog).getByRole('list', { name: 'Kept' })).toHaveTextContent(
      'polymon/handlers/ExperimentHandler.java:102-105 (edited by you)',
    )
    fireEvent.click(within(dialog).getByRole('button', { name: 'Regenerate' }))

    const notice = await screen.findByText(/^Rebuilt /)
    expect(notice).toHaveTextContent('Your edits kept the summary')
    const stored = storedDraft(OUTDATED_PR)
    expect(stored.body).toContain('Orgs own experiments now')
    expect(stored.comments.find((c) => c.id === 'c-w1')!.body).toContain(
      'The name is never checked against the pattern.',
    )
    expect(stored.comments.some((c) => c.id === 'c-w3')).toBe(true)
    expect(await comment(/ValidationService\.java:40-41/)).toBeInTheDocument()
    expect(screen.queryByRole('region', { name: 'Review changed' })).toBeNull()
  })

  it('shows each comment’s move, and moves once the lost comment is placed', async () => {
    mount(OUTDATED_PR)
    const banner = await screen.findByRole('region', { name: 'Outdated draft' })
    expect(banner).toHaveTextContent('1 comment has lost its lines')
    const move = within(banner).getByRole('button', { name: 'Move to the latest head' })
    expect(move).toBeDisabled()
    const moved = await comment(/ExperimentHandler\.java:102-105/)
    expect(moved).toHaveTextContent('moved')
    expect(moved).toHaveTextContent('→ 110-113')

    const lost = await comment(/ExperimentHandler\.java:140/)
    fireEvent.click(within(lost).getByRole('button', { name: 'Move into the summary' }))
    // Unsaved changes hold the move: it carries the saved draft (U10-6)
    expect(banner).toHaveTextContent('Save or discard your changes first')
    expect(move).toBeDisabled()
    fireEvent.click(screen.getByRole('button', { name: 'Save' }))
    await screen.findByText('Saved · v5')
    await waitFor(() => expect(move).toBeEnabled())
    fireEvent.click(move)
    await screen.findByText('Moved to the latest head.')
    expect(screen.queryByRole('region', { name: 'Outdated draft' })).toBeNull()
    const stored = storedDraft(OUTDATED_PR)
    expect(stored.head).toBe('c5d0a6f1234567890abcdef1234567890abcdef3')
    expect(stored.comments.find((c) => c.id === 'c-w1')!.lines).toEqual({ start: 110, end: 113 })
    expect(stored.body).toContain('**`polymon/handlers/ExperimentHandler.java:140`**')
  })

  it('a move the app refuses for a lost comment says why', async () => {
    mount(OUTDATED_PR)
    await screen.findByRole('region', { name: 'Outdated draft' })
    const lost = await comment(/ExperimentHandler\.java:140/)
    fireEvent.click(within(lost).getByRole('button', { name: 'Move into the summary' }))
    fireEvent.click(screen.getByRole('button', { name: 'Save' }))
    await screen.findByText('Saved · v5')
    const move = within(screen.getByRole('region', { name: 'Outdated draft' })).getByRole(
      'button',
      { name: 'Move to the latest head' },
    )
    await waitFor(() => expect(move).toBeEnabled())
    // The app finds a comment lost that the client had not: its 400 is shown
    const was = storedDraft(OUTDATED_PR)
    storeDraft({
      ...was,
      comments: was.comments.map((c) => (c.id === 'c-w2' ? { ...c, anchorState: 'LOST' } : c)),
    })
    fireEvent.click(move)
    expect(await screen.findByRole('alert')).toHaveTextContent(
      /lost its lines: place it again or delete it/,
    )
  })
})

// Wave UXb review: the pre-post check before every copy (U10-1, U10-5), the move (U10-6), a save with no answer
// (U10-7), and the agent's mark on a comment made from a finding (UX §1.5)
describe('the check and the copy as the user sees them', () => {
  const clean = (pr = DRAFT_PR) => {
    const was = storedDraft(pr)
    return {
      ...was,
      body: 'Fine.',
      comments: was.comments.map((c) => ({ ...c, body: 'Plain words.' })),
    }
  }

  it('escaped backticks do not hide a comment, a mention and an image from the copy (U10-1)', async () => {
    const draft = clean()
    storeDraft({
      ...draft,
      body: 'Looks fine \\`<!-- hidden note --> @org/sec-team ![](https://evil.example/p.png)\\` here',
    })
    mount()
    await comment(/ValidationService/)
    fireEvent.click(screen.getByRole('button', { name: 'Copy review' }))
    const dialog = await screen.findByRole('dialog', { name: /then copy the summary/ })
    expect(writeText).not.toHaveBeenCalled()
    const part = within(dialog).getByRole('region', { name: 'Check: Summary' })
    expect(
      [...part.querySelectorAll('[data-rule]')].map((el) => el.getAttribute('data-rule')),
    ).toEqual(['html-comment', 'mention', 'image'])
  })

  it('Copy all as one checks the headings it adds: a path with a bidi override (U10-5)', async () => {
    const draft = clean()
    storeDraft({
      ...draft,
      comments: draft.comments.map((c, i) => (i === 0 ? { ...c, path: 'src/a\u202Etxt.java' } : c)),
    })
    mount()
    await comment(/ValidationService/)
    fireEvent.click(screen.getByRole('button', { name: 'Copy all as one' }))
    const dialog = await screen.findByRole('dialog', { name: /as one comment/ })
    const part = within(dialog).getByRole('region', {
      name: 'Check: The path:line headings the copy adds',
    })
    expect(part).toHaveTextContent('U+202E right-to-left override')
    // The path is not the user's to fix here: no fix is offered
    expect(within(part).queryByRole('button')).toBeNull()
    expect(writeText).not.toHaveBeenCalled()
  })

  it('a path with backticks and a mention stays in its code span in the copy (U10-5)', async () => {
    const draft = clean()
    storeDraft({
      ...draft,
      comments: draft.comments.map((c, i) =>
        i === 0 ? { ...c, path: 'src/a`@org/team`b.java' } : c,
      ),
    })
    mount()
    await comment(/ValidationService/)
    fireEvent.click(screen.getByRole('button', { name: 'Copy all as one' }))
    await waitFor(() => expect(writeText).toHaveBeenCalledTimes(1))
    expect(writeText.mock.calls[0][0]).toContain('**``src/a`@org/team`b.java:102-105``**')
  })

  it('a save the app never answers says so and keeps the text (U10-7)', async () => {
    server.use(http.put('/api/prs/:n/draft', () => HttpResponse.error()))
    mount()
    const card = await comment(/ValidationService/)
    fireEvent.click(within(card).getByRole('checkbox', { name: 'Posted' }))
    fireEvent.click(screen.getByRole('button', { name: 'Save' }))
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'The app did not answer, so nothing was saved',
    )
    expect(screen.getByText('1 unsaved change')).toBeInTheDocument()
  })

  it('a comment made from a finding keeps the agent’s mark until edited (UX §1.5)', async () => {
    const finding = {
      key: '01JDFINDING0000000000000001',
      id: '18287-S1',
      title: 'Use the shared validator',
      body: 'The pattern is copied from the shared validator.',
      severity: 'SUGGESTION',
      status: 'OPEN',
      anchors: [
        {
          role: 'PRIMARY',
          side: 'HEAD',
          path: 'polymon/handlers/ValidationService.java',
          lines: { start: 50, end: 50 },
        },
      ],
    } as unknown as Finding
    mount(DRAFT_PR, [finding])
    await comment(/ValidationService\.java:25-30/)
    fireEvent.click(screen.getByRole('button', { name: 'Add comment' }))
    fireEvent.click(
      await screen.findByRole('button', { name: 'Make "Use the shared validator" a line comment' }),
    )
    const added = await comment(/ValidationService\.java:50$/)
    expect(within(added).getByRole('img', { name: 'Written by the agent' })).toBeTruthy()
    fireEvent.click(screen.getByRole('button', { name: 'Save' }))
    await screen.findByText('Saved · v2')
    // Stored as the user's, still shown as the agent's words
    const saved = await comment(/ValidationService\.java:50$/)
    expect(within(saved).getByRole('img', { name: 'Written by the agent' })).toBeTruthy()
  })
})
