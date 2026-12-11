import { fireEvent, screen, waitFor, within } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { sessionHandlers } from '../../../mocks/session'
import { setupServer } from 'msw/node'
import { QueryClientProvider, type QueryClient } from '@tanstack/react-query'
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import {
  DIFF_MOCK_BASE,
  DIFF_MOCK_FILE_COUNT,
  DIFF_MOCK_HEAD,
  DIFF_MOCK_PR,
  HOSTILE_LINE,
  HOSTILE_MARKDOWN,
  HOSTILE_PATH,
  diffHandlers,
  diffMockFile,
  diffMockFindings,
  diffMockHints,
  diffMockThreads,
  resetDiffMocks,
} from '../../../mocks/diff'
import { diffKeys } from '../api'
import { FakeIntersectionObserver, renderWithQueries } from '../testing'
import type { FocusedDiffProps } from './FocusedDiff'
import { DiffWorkspace, type DiffWorkspaceProps } from './DiffWorkspace'
import { buildTree, filesInTreeOrder } from '../model/tree'

// Every string handed to the sanitiser, to check that untrusted Markdown goes nowhere else
const sanitised = vi.hoisted(() => [] as string[])

vi.mock('../../review/markdown', async (importOriginal) => {
  const actual = await importOriginal<typeof import('../../review/markdown')>()
  return {
    ...actual,
    SafeMarkdown: (props: Parameters<typeof actual.SafeMarkdown>[0]) => {
      sanitised.push(props.children)
      return <actual.SafeMarkdown {...props} />
    },
  }
})

// How long the stand-in editor takes to add its view zones. Zero adds none, as before FIX-31
const editorDelay = vi.hoisted(() => ({ ms: 0 }))
// How long the stand-in's zones have no box, as Monaco's in a hidden region: -1 never gets one (F31-1)
const editorUnboxed = vi.hoisted(() => ({ ms: 0 }))

// Monaco cannot run in happy-dom. The Playwright smoke covers the real editor. With a delay, the stand-in adds its
// view zones late, as Monaco does on a cold chunk or a large file
vi.mock('./FocusedDiff', async () => {
  const { useEffect, useState } = await import('react')
  const { editorZones } = await import('../model/placements')
  const { ZoneList } = await import('./ZoneList')
  return {
    default: function FocusedDiffStandIn({ diff, mode, zones }: FocusedDiffProps) {
      const [shown, setShown] = useState(false)
      const [unboxed, setUnboxed] = useState(editorUnboxed.ms !== 0)
      useEffect(() => {
        if (editorDelay.ms === 0) return
        const timer = setTimeout(() => setShown(true), editorDelay.ms)
        return () => clearTimeout(timer)
      }, [])
      useEffect(() => {
        if (editorUnboxed.ms <= 0) return
        const timer = setTimeout(() => setUnboxed(false), editorUnboxed.ms)
        return () => clearTimeout(timer)
      }, [])
      return (
        <div data-testid="focused-diff" data-path={diff.path} data-mode={mode}>
          {zones.bySlot.size} zone lines
          {shown &&
            editorZones(zones.bySlot, mode, diff.hunks).map((zone) => (
              <div
                key={zone.key}
                className="diff-zone-host"
                style={unboxed ? { display: 'none', height: '0px' } : undefined}
              >
                <ZoneList items={zone.items} />
              </div>
            ))}
        </div>
      )
    },
  }
})

// Mutating calls fetch a session token first (shared API client)
const server = setupServer(...diffHandlers, ...sessionHandlers)
// Keyed by id: with two servers listening, MSW reports a request to each listener more than once
const seen = new Map<string, Request>()
server.events.on('request:start', ({ request, requestId }) => {
  if (!seen.has(requestId)) seen.set(requestId, request.clone())
})
const requestLog = () => [...seen.values()]

beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
beforeEach(() => {
  vi.stubGlobal('IntersectionObserver', FakeIntersectionObserver)
  FakeIntersectionObserver.revealOnObserve = true
})
let client: QueryClient | undefined
afterEach(async () => {
  // Let every request finish while the server still answers it, so none reaches the network
  const last = client
  if (last) await waitFor(() => expect(last.isFetching() + last.isMutating()).toBe(0))
  client = undefined
  server.resetHandlers()
  resetDiffMocks()
  FakeIntersectionObserver.reset()
  vi.unstubAllGlobals()
  editorDelay.ms = 0
  editorUnboxed.ms = 0
  seen.clear()
  sanitised.length = 0
})
afterAll(() => server.close())

const pathOf = (index: number) => diffMockFile(index).changed.path
// A later head of the mock PR: the mocks answer the same files for any head
const NEW_HEAD = 'c0ffee0000000000000000000000000000018341'

function setup(props: Partial<DiffWorkspaceProps> = {}) {
  const onOpenFinding = vi.fn()
  const result = renderWithQueries(
    <DiffWorkspace
      pr={DIFF_MOCK_PR}
      head={DIFF_MOCK_HEAD}
      onOpenFinding={onOpenFinding}
      {...props}
    />,
  )
  client = result.client
  return { onOpenFinding, ...result }
}

/** Waits for the stacked files. */
async function cards() {
  return screen.findAllByRole('region')
}

function card(index: number): HTMLElement {
  return screen.getByRole('region', { name: pathOf(index) })
}

function diffRequests(): string[] {
  return requestLog()
    .filter((r) => new URL(r.url).pathname === `/api/prs/${DIFF_MOCK_PR}/diff`)
    .map((r) => new URL(r.url).searchParams.get('path')!)
}

/** The diff row showing a line's text, and the zone row under it if there is one. */
function rowWithText(scope: HTMLElement, text: string) {
  const cell = within(scope).getByText(text.trim(), { selector: 'td.code' })
  const row = cell.closest('tr')!
  const next = row.nextElementSibling
  return { row, zone: next?.classList.contains('light-diff-zone') ? (next as HTMLElement) : null }
}

function addedLine(file: number, headLine: number): string {
  const line = diffMockFile(file)
    .diff.hunks.flatMap((h) => h.lines)
    .find((l) => l.kind !== 'REMOVED' && l.headLine === headLine)
  return line!.text
}

function removedLine(file: number, baseLine: number): string {
  const line = diffMockFile(file)
    .diff.hunks.flatMap((h) => h.lines)
    .find((l) => l.kind === 'REMOVED' && l.baseLine === baseLine)
  return line!.text
}

async function waitForDiff(index: number) {
  await waitFor(() => expect(card(index).querySelector('table.light-diff')).not.toBeNull())
}

describe('the stack', () => {
  it('stacks every file in the tree order, with change kind, findings and viewed totals', async () => {
    setup()
    await cards()
    const stackOrder = [...document.querySelectorAll('section.file-diff')].map((el) =>
      el.getAttribute('data-path'),
    )
    const files = Array.from({ length: DIFF_MOCK_FILE_COUNT }, (_, i) => diffMockFile(i).changed)
    expect(stackOrder).toEqual(filesInTreeOrder(buildTree(files)).map((f) => f.path))
    expect(new Set(stackOrder).size).toBe(DIFF_MOCK_FILE_COUNT)

    // File 0 has a blocker and a suggestion
    const header = card(0).querySelector('header')!
    expect(within(header).getByText('modified')).toBeInTheDocument()
    expect(within(header).getByText('2 findings').closest('.sk-badge')).toHaveClass(
      'sk-tone-danger',
    )
    expect(within(card(7)).getByText('added')).toBeInTheDocument()
    expect(within(card(13)).getByText('deleted')).toBeInTheDocument()
    expect(within(card(21)).getByText('renamed')).toBeInTheDocument()
    expect(screen.getByText('4 of 40 files viewed')).toBeInTheDocument()
  })

  it('falls back to the file list count before the findings load', async () => {
    server.use(http.get('/api/prs/:n/findings', () => new HttpResponse(null, { status: 500 })))
    setup()
    await screen.findByText(/Could not load the findings/)
    const count = within(card(0)).getByText('2 findings')
    expect(count.closest('.sk-badge')).toHaveClass('sk-tone-neutral')
  })

  it('shows an error when the files cannot be loaded', async () => {
    server.use(http.get('/api/prs/:n/files', () => new HttpResponse(null, { status: 500 })))
    setup()
    expect(await screen.findByText('Could not load the changed files')).toBeInTheDocument()
  })

  it('says why when git cannot give the diff of the head', async () => {
    server.use(
      http.get('/api/prs/:n/files', () =>
        HttpResponse.json(
          {
            title: 'Service Unavailable',
            status: 503,
            code: 'DIFF_UNAVAILABLE',
            detail: 'The diff of this head cannot be read',
            errors: ['git diff output is over the cap: <b>a...b</b>'],
          },
          { status: 503, headers: { 'Content-Type': 'application/problem+json' } },
        ),
      ),
    )
    setup()
    const alert = await screen.findByRole('alert')
    expect(alert).toHaveTextContent("This PR's diff can't be shown.")
    expect(alert).toHaveTextContent('over 16 MiB')
    expect(within(alert).getByRole('list', { name: 'Why' })).toHaveTextContent(
      'git diff output is over the cap: <b>a...b</b>',
    )
    expect(alert.querySelector('b')).toBeNull()
  })
})

describe('code links', () => {
  it('links a file to the code screen at the head, with the merge-base to compare with (UI4-5)', async () => {
    client = renderWithQueries(
      <DiffWorkspace
        pr={DIFF_MOCK_PR}
        head={DIFF_MOCK_HEAD}
        mergeBase={DIFF_MOCK_BASE}
        onOpenFinding={vi.fn()}
      />,
    ).client
    await cards()
    const path = pathOf(0)
    const link = within(card(0)).getByRole('link', { name: 'View the file' })
    expect(link.getAttribute('href')).toBe(
      `/code/${DIFF_MOCK_HEAD}/${path.split('/').map(encodeURIComponent).join('/')}?base=${DIFF_MOCK_BASE}`,
    )
    // A deleted file is not at the head
    expect(within(card(13)).queryByRole('link', { name: 'View the file' })).toBeNull()
  })

  it('opens the file through the page, so the trail keeps the PR, with the merge-base (N21-8)', async () => {
    const navigateCode = vi.fn()
    client = renderWithQueries(
      <DiffWorkspace
        pr={DIFF_MOCK_PR}
        head={DIFF_MOCK_HEAD}
        mergeBase={DIFF_MOCK_BASE}
        onOpenFinding={vi.fn()}
        code={{ navigateCode }}
      />,
    ).client
    await cards()
    const link = within(card(0)).getByRole('link', { name: 'View the file' })
    // A plain click is the page's own navigation, not a page load
    expect(fireEvent.click(link)).toBe(false)
    expect(navigateCode).toHaveBeenCalledWith({
      sha: DIFF_MOCK_HEAD,
      path: pathOf(0),
      base: DIFF_MOCK_BASE,
    })
    // A click with a modifier opens a tab, as a link does
    navigateCode.mockClear()
    expect(fireEvent.click(link, { metaKey: true })).toBe(true)
    expect(navigateCode).not.toHaveBeenCalled()
  })
})

describe('lazy mounting', () => {
  it('fetches and renders a file only once it comes near the viewport', async () => {
    FakeIntersectionObserver.revealOnObserve = false
    setup()
    await cards()
    expect(diffRequests()).toEqual([])
    expect(document.querySelector('table.light-diff')).toBeNull()

    FakeIntersectionObserver.reveal((el) => el.getAttribute('data-path') === pathOf(1))
    await waitForDiff(1)
    expect(diffRequests()).toEqual([pathOf(1)])
    expect(card(0).querySelector('table.light-diff')).toBeNull()
  })

  it('reserves space for a file that is not mounted yet', async () => {
    FakeIntersectionObserver.revealOnObserve = false
    setup()
    await cards()
    const body = card(0).querySelector<HTMLElement>('.file-diff-body')!
    expect(body.style.minHeight).not.toBe('')
  })

  it('unmounts a file far from the viewport and keeps its height', async () => {
    setup()
    await waitForDiff(1)
    const body = card(1).querySelector<HTMLElement>('.file-diff-body')!
    Object.defineProperty(body, 'offsetHeight', { configurable: true, value: 1234 })

    FakeIntersectionObserver.hide((el) => el.getAttribute('data-path') === pathOf(1))

    await waitFor(() => expect(card(1).querySelector('table.light-diff')).toBeNull())
    expect(body.style.minHeight).toBe('1234px')

    FakeIntersectionObserver.reveal((el) => el.getAttribute('data-path') === pathOf(1))
    await waitForDiff(1)
  })

  it('keeps every file as it was while the diff is hidden, so Back to diff shows the same file (U8-3)', async () => {
    setup()
    await waitForDiff(1)
    // An unchanged file takes the centre: the diff pane is hidden and every card reads as far away
    const second = card(1)
    const pane = second.closest<HTMLElement>('.diff-workspace')!
    pane.hidden = true
    FakeIntersectionObserver.hide()
    await new Promise((resolve) => setTimeout(resolve, 20))
    expect(second.querySelector('table.light-diff')).not.toBeNull()
    pane.hidden = false
  })

  it('keeps the focused file mounted when it scrolls away', async () => {
    setup()
    await waitForDiff(0)
    fireEvent.click(within(card(0)).getByRole('button', { name: 'Open in editor' }))
    await within(card(0)).findByTestId('focused-diff')

    FakeIntersectionObserver.hide((el) => el.getAttribute('data-path') === pathOf(0))

    expect(within(card(0)).getByTestId('focused-diff')).toBeInTheDocument()
  })

  it('says a diff the server sent as too large is not rendered and offers the editor', async () => {
    server.use(
      http.get('/api/prs/:n/diff', ({ request }) => {
        if (new URL(request.url).searchParams.get('path') !== pathOf(1)) return undefined
        return HttpResponse.json({ ...diffMockFile(1).diff, hunks: [], tooLarge: true })
      }),
    )
    setup()
    await cards()
    expect(await within(card(1)).findByText('Large diff not rendered')).toBeInTheDocument()
    expect(card(1).querySelector('table.light-diff')).toBeNull()
    expect(within(card(1)).queryByText('No changed lines')).toBeNull()

    fireEvent.click(within(card(1)).getByRole('button', { name: 'Show in the editor' }))
    expect(await within(card(1)).findByTestId('focused-diff')).toBeInTheDocument()
  })

  it('does not fetch the diff of a binary file', async () => {
    setup()
    await waitForDiff(0)
    expect(within(card(29)).getByText('Binary file not shown')).toBeInTheDocument()
    expect(diffRequests()).not.toContain(pathOf(29))
  })
})

describe('zones', () => {
  it('shows a finding under its anchored line with severity and title', async () => {
    setup()
    await waitForDiff(0)
    const blocker = diffMockFindings[0]
    const { zone } = rowWithText(card(0), addedLine(0, blocker.anchors[0].lines.end))
    expect(zone).not.toBeNull()
    const finding = within(zone!).getByRole('button', { name: blocker.title })
    expect(finding.closest('.diff-zone')).toHaveClass('diff-zone-blocker')
    expect(within(zone!).getByText('Blocker')).toBeInTheDocument()
    // The agent wrote it: the Skeptic mark (UX §1.5)
    expect(
      within(zone!).getAllByRole('img', { name: 'Written by the agent' }).length,
    ).toBeGreaterThan(0)
    expect(within(zone!).getByText(blocker.fileId!)).toBeInTheDocument()
  })

  it('opens the finding panel from a zone', async () => {
    const { onOpenFinding } = setup()
    await waitForDiff(0)
    fireEvent.click(within(card(0)).getByRole('button', { name: diffMockFindings[0].title }))
    expect(onOpenFinding).toHaveBeenCalledWith(diffMockFindings[0].key, 'diff')
  })

  it('shows a hint under its line after the findings there', async () => {
    setup()
    await waitForDiff(0)
    const hint = diffMockHints[0]
    const { zone } = rowWithText(card(0), addedLine(0, hint.anchor!.lines.end))
    const cards = zone!.querySelectorAll('.diff-zone')
    expect([...cards].map((c) => c.classList.contains('diff-zone-hint'))).toEqual([false, true])
    expect(within(cards[1] as HTMLElement).getByText('Hint · Risk')).toBeInTheDocument()
  })

  it('shows a GitHub thread with its comments', async () => {
    setup()
    await waitForDiff(1)
    const thread = diffMockThreads[0]
    const { zone } = rowWithText(card(1), addedLine(1, thread.line))
    const threadZone = zone!.querySelector('.diff-zone-thread') as HTMLElement
    expect(within(threadZone).getByText('charlie')).toBeInTheDocument()
    expect(within(threadZone).getByText('it is')).toBeInTheDocument()
  })

  it("drops a GitHub comment's raw HTML rather than showing its markup (first look, 2026-12-10)", async () => {
    setup()
    await waitForDiff(1)
    const thread = diffMockThreads[0]
    const { zone } = rowWithText(card(1), addedLine(1, thread.line))
    const threadZone = zone!.querySelector('.diff-zone-thread') as HTMLElement
    expect(within(threadZone).getByText('review-bot')).toBeInTheDocument()
    // The bot's Markdown is rendered, its comment and picture are gone, not shown as text and not as HTML
    expect(within(threadZone).getByText('Potential issue:')).toBeInTheDocument()
    expect(threadZone.textContent).not.toMatch(/<!--|<picture|<img|<source|auto-generated/)
    expect(threadZone.querySelector('picture, source, img')).toBeNull()
  })

  it('folds a resolved thread', async () => {
    setup()
    await waitForDiff(5)
    const resolved = card(5).querySelector('.diff-zone-thread.resolved')!
    expect(
      within(resolved as HTMLElement).getByText('Resolved thread · 1 comment'),
    ).toBeInTheDocument()
    expect(resolved.querySelector('details')).not.toHaveAttribute('open')
  })

  it('puts a base anchor under the removed line', async () => {
    setup()
    await waitForDiff(2)
    const finding = diffMockFindings[2]
    const { row, zone } = rowWithText(card(2), removedLine(2, finding.anchors[0].lines.end))
    expect(row).toHaveClass('removed')
    expect(within(zone!).getByRole('button', { name: finding.title })).toBeInTheDocument()
  })

  it('lists findings outside the changed lines above the diff', async () => {
    setup()
    await waitForDiff(0)
    const unplaced = card(0).querySelector('.file-diff-unplaced') as HTMLElement
    expect(within(unplaced).getByRole('button', { name: diffMockFindings[5].title })).toBeTruthy()
    expect(within(unplaced).getByText('Outside the changed lines')).toBeInTheDocument()
  })

  it('keeps the zones in split view', async () => {
    setup()
    await waitForDiff(0)
    fireEvent.click(screen.getByRole('button', { name: 'Split' }))
    expect(card(0).querySelector('table.light-diff-split')).not.toBeNull()
    expect(screen.getByRole('button', { name: 'Split' })).toHaveAttribute('aria-pressed', 'true')
    const { row, zone } = rowWithText(
      card(0),
      addedLine(0, diffMockFindings[0].anchors[0].lines.end),
    )
    expect(row.querySelectorAll('td')).toHaveLength(6)
    expect(within(zone!).getByRole('button', { name: diffMockFindings[0].title })).toBeTruthy()
  })
})

describe('untrusted text', () => {
  it('passes every finding body, hint and comment through the sanitiser', async () => {
    setup()
    for (const index of [0, 1, 2, 5, 12, 39]) await waitForDiff(index)
    const expected = [
      ...diffMockFindings.map((f) => f.body!),
      diffMockHints[0].text,
      ...diffMockThreads.flatMap((t) => t.comments.map((c) => c.body)),
    ]
    for (const text of expected) expect(sanitised).toContain(text)
    expect(sanitised).toContain(HOSTILE_MARKDOWN)
  })

  it('renders hostile names, titles and lines as text only', async () => {
    setup()
    await waitForDiff(1)
    await waitForDiff(33)
    const workspace = document.querySelector('.diff-workspace')!
    expect(workspace.querySelector('script, iframe, b')).toBeNull()
    expect(workspace.querySelector('img[src="x"]')).toBeNull()
    expect(workspace.querySelector('a[href^="javascript"]')).toBeNull()
    expect(workspace.querySelector('img[src^="https://evil"]')).toBeNull()

    expect(within(card(33)).getByText(HOSTILE_PATH, { selector: '.file-diff-path' })).toBeTruthy()
    expect(within(card(33)).getByText(HOSTILE_LINE)).toBeTruthy()
    expect(
      within(card(1)).getByRole('button', { name: '<b>Unescaped</b> title stays text' }),
    ).toBeTruthy()
    expect((window as unknown as { __diffXss?: boolean }).__diffXss).toBeUndefined()
  })
})

describe('viewed state', () => {
  it('saves a viewed mark for the head and collapses the file', async () => {
    setup()
    await waitForDiff(0)
    const checkbox = within(card(0)).getByRole('checkbox', { name: 'Viewed' })
    expect(checkbox).not.toBeChecked()

    fireEvent.click(checkbox)

    await waitFor(() =>
      expect(within(card(0)).getByRole('checkbox', { name: 'Viewed' })).toBeChecked(),
    )
    expect(card(0).querySelector('.file-diff-body')).toHaveAttribute('hidden')
    expect(screen.getByText('5 of 40 files viewed')).toBeInTheDocument()

    const put = requestLog().find((r) => r.method === 'PUT')!
    const url = new URL(put.url)
    expect(url.pathname).toBe(`/api/prs/${DIFF_MOCK_PR}/viewed`)
    expect(url.searchParams.get('head')).toBe(DIFF_MOCK_HEAD)
    expect(url.searchParams.get('path')).toBe(pathOf(0))
    expect(put.headers.get('X-Skeptic')).toBe('1')
    expect(await put.json()).toEqual({ viewed: true })
  })

  it('keeps the mark after the files are fetched again', async () => {
    const { client } = setup()
    await waitForDiff(0)
    fireEvent.click(within(card(0)).getByRole('checkbox', { name: 'Viewed' }))
    await waitFor(() => expect(requestLog().some((r) => r.method === 'PUT')).toBe(true))

    await client.invalidateQueries({ queryKey: ['prFiles'] })
    await client.refetchQueries({ queryKey: ['prFiles'] })
    expect(within(card(0)).getByRole('checkbox', { name: 'Viewed' })).toBeChecked()

    const response = await fetch(
      `${window.location.origin}/api/prs/${DIFF_MOCK_PR}/viewed?path=${encodeURIComponent(pathOf(0))}`,
    )
    expect(await response.json()).toEqual({ viewed: true })
  })

  it('clears a viewed mark and opens the file again', async () => {
    setup()
    await cards()
    const checkbox = within(card(4)).getByRole('checkbox', { name: 'Viewed' })
    expect(checkbox).toBeChecked()
    expect(card(4).querySelector('.file-diff-body')).toHaveAttribute('hidden')

    fireEvent.click(checkbox)

    await waitFor(() =>
      expect(within(card(4)).getByRole('checkbox', { name: 'Viewed' })).not.toBeChecked(),
    )
    await waitForDiff(4)
  })

  it('reverts the mark when saving fails', async () => {
    server.use(http.put('/api/prs/:n/viewed', () => new HttpResponse(null, { status: 500 })))
    setup()
    await waitForDiff(0)
    fireEvent.click(within(card(0)).getByRole('checkbox', { name: 'Viewed' }))

    expect(await screen.findByText('Could not save the viewed state')).toBeInTheDocument()
    expect(within(card(0)).getByRole('checkbox', { name: 'Viewed' })).not.toBeChecked()
  })

  it('opens a file the user collapsed again when a new head arrives', async () => {
    const { rerender } = setup()
    await waitForDiff(0)
    fireEvent.click(within(card(0)).getByRole('button', { name: 'Collapse file' }))
    expect(card(0).querySelector('.file-diff-body')).toHaveAttribute('hidden')

    // The new head's file list is already cached (a head seen before), so the cards stay mounted
    client!.setQueryData(
      diffKeys.files(DIFF_MOCK_PR, NEW_HEAD),
      client!.getQueryData(diffKeys.files(DIFF_MOCK_PR, DIFF_MOCK_HEAD)),
    )
    rerender(
      <QueryClientProvider client={client!}>
        <DiffWorkspace pr={DIFF_MOCK_PR} head={NEW_HEAD} onOpenFinding={vi.fn()} />
      </QueryClientProvider>,
    )

    await waitFor(() =>
      expect(card(0).querySelector('.file-diff-body')).not.toHaveAttribute('hidden'),
    )
    await waitForDiff(0)
  })

  it('does not fetch a viewed file until it is opened', async () => {
    setup()
    await waitForDiff(0)
    expect(diffRequests()).not.toContain(pathOf(4))

    fireEvent.click(within(card(4)).getByRole('button', { name: 'Expand file' }))
    await waitForDiff(4)
    expect(diffRequests()).toContain(pathOf(4))
    expect(within(card(4)).getByRole('button', { name: 'Collapse file' })).toBeInTheDocument()
  })
})

describe('focused file', () => {
  it('opens one file at a time in the editor', async () => {
    setup()
    await waitForDiff(0)
    fireEvent.click(within(card(12)).getByRole('button', { name: 'Open in editor' }))

    const editor = await within(card(12)).findByTestId('focused-diff')
    expect(editor).toHaveAttribute('data-path', pathOf(12))
    expect(editor).toHaveTextContent('1 zone lines')
    expect(card(12)).toHaveClass('focused')
    expect(card(12).querySelector('table.light-diff')).toBeNull()

    fireEvent.click(within(card(0)).getByRole('button', { name: 'Open in editor' }))
    await within(card(0)).findByTestId('focused-diff')
    expect(screen.getAllByTestId('focused-diff')).toHaveLength(1)
    expect(card(12).querySelector('table.light-diff')).not.toBeNull()
  })

  it('closes the editor and returns to the light diff', async () => {
    setup()
    await waitForDiff(0)
    fireEvent.click(within(card(0)).getByRole('button', { name: 'Open in editor' }))
    await within(card(0)).findByTestId('focused-diff')

    fireEvent.click(within(card(0)).getByRole('button', { name: 'Close editor' }))
    expect(within(card(0)).queryByTestId('focused-diff')).toBeNull()
    expect(card(0).querySelector('table.light-diff')).not.toBeNull()
  })

  it('passes the layout to the editor', async () => {
    setup()
    await waitForDiff(0)
    fireEvent.click(screen.getByRole('button', { name: 'Split' }))
    fireEvent.click(within(card(0)).getByRole('button', { name: 'Open in editor' }))
    expect(await within(card(0)).findByTestId('focused-diff')).toHaveAttribute('data-mode', 'split')
  })

  it('opens a viewed file when it is focused', async () => {
    setup()
    await cards()
    fireEvent.click(within(card(4)).getByRole('button', { name: 'Open in editor' }))
    expect(await within(card(4)).findByTestId('focused-diff')).toBeInTheDocument()
  })

  it('focuses with Enter, closes with Escape and moves between files with the arrows', async () => {
    setup()
    await waitForDiff(0)
    const headers = document.querySelectorAll<HTMLElement>('.file-diff-header')
    fireEvent.keyDown(headers[0], { key: 'Enter' })
    expect(await screen.findByTestId('focused-diff')).toHaveAttribute(
      'data-path',
      headers[0].closest('section')!.getAttribute('data-path'),
    )
    fireEvent.keyDown(headers[0], { key: 'Escape' })
    expect(screen.queryByTestId('focused-diff')).toBeNull()

    headers[0].focus()
    fireEvent.keyDown(headers[0], { key: 'ArrowDown' })
    expect(document.activeElement).toBe(headers[1])
    fireEvent.keyDown(headers[1], { key: 'ArrowUp' })
    expect(document.activeElement).toBe(headers[0])
  })

  it('does not open the editor for a binary file', async () => {
    setup()
    await cards()
    expect(within(card(29)).getByRole('button', { name: 'Open in editor' })).toBeDisabled()
  })
})

describe('pane sync (P9)', () => {
  it('reports the topmost file shown as the active one when the diff scrolls', async () => {
    const onActiveChange = vi.fn()
    setup({ onActiveChange })
    await cards()
    // Every card reports itself on observe: the first one stacked is at the top
    await waitFor(() => expect(onActiveChange).toHaveBeenLastCalledWith(stackedPath(0)))
    onActiveChange.mockClear()

    // Scrolled: only a later file is in the band at the top
    FakeIntersectionObserver.hide()
    FakeIntersectionObserver.reveal((el) => el.getAttribute('data-path') === pathOf(12))
    await waitFor(() => expect(onActiveChange).toHaveBeenLastCalledWith(pathOf(12)))
  })

  it('jumps to a file: scrolls its card to the top, opens it and focuses its header', async () => {
    const scrolled: string[] = []
    vi.spyOn(HTMLElement.prototype, 'scrollIntoView').mockImplementation(function (
      this: HTMLElement,
    ) {
      scrolled.push(this.dataset.path ?? this.className)
    })
    const { rerender } = setup()
    await cards()
    // File 4 is viewed, so collapsed
    expect(card(4).querySelector('.file-diff-body')).toHaveAttribute('hidden')
    rerender(
      <QueryClientProvider client={client!}>
        <DiffWorkspace
          pr={DIFF_MOCK_PR}
          head={DIFF_MOCK_HEAD}
          onOpenFinding={vi.fn()}
          reveal={{ path: pathOf(4), nonce: 1 }}
        />
      </QueryClientProvider>,
    )
    await waitFor(() => expect(scrolled).toContain(pathOf(4)))
    expect(card(4).querySelector('.file-diff-body')).not.toHaveAttribute('hidden')
    expect(document.activeElement).toBe(card(4).querySelector('.file-diff-header'))
    vi.restoreAllMocks()
  })

  it('scrolls a far file to the top again while the files above it grow, until it stays put (U8-1)', async () => {
    const scrolls: string[] = []
    // The cards above mount and grow after the first scroll: the card is pushed 900 px down, twice
    let pushed = 0
    vi.spyOn(HTMLElement.prototype, 'scrollIntoView').mockImplementation(function (
      this: HTMLElement,
    ) {
      scrolls.push(this.dataset.path ?? this.className)
    })
    const real = HTMLElement.prototype.getBoundingClientRect
    vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockImplementation(function (
      this: HTMLElement,
    ) {
      if (this.dataset.path === pathOf(4)) {
        const top = Math.min(pushed, 2) * 900
        pushed++
        return { ...real.call(this).toJSON(), top } as DOMRect
      }
      return real.call(this)
    })
    const { rerender } = setup()
    await cards()
    rerender(
      <QueryClientProvider client={client!}>
        <DiffWorkspace
          pr={DIFF_MOCK_PR}
          head={DIFF_MOCK_HEAD}
          onOpenFinding={vi.fn()}
          reveal={{ path: pathOf(4), nonce: 5 }}
        />
      </QueryClientProvider>,
    )
    await waitFor(() => expect(scrolls.filter((p) => p === pathOf(4)).length).toBeGreaterThan(1))
    vi.restoreAllMocks()
  })

  it('stops settling a jump once the user scrolls the pane (U8-1)', async () => {
    const scrolls: string[] = []
    vi.spyOn(HTMLElement.prototype, 'scrollIntoView').mockImplementation(function (
      this: HTMLElement,
    ) {
      scrolls.push(this.dataset.path ?? this.className)
    })
    let shift = 0
    const real = HTMLElement.prototype.getBoundingClientRect
    vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockImplementation(function (
      this: HTMLElement,
    ) {
      if (this.dataset.path === pathOf(4))
        return { ...real.call(this).toJSON(), top: shift } as DOMRect
      return real.call(this)
    })
    const { rerender } = setup()
    await cards()
    rerender(
      <QueryClientProvider client={client!}>
        <DiffWorkspace
          pr={DIFF_MOCK_PR}
          head={DIFF_MOCK_HEAD}
          onOpenFinding={vi.fn()}
          reveal={{ path: pathOf(4), nonce: 6 }}
        />
      </QueryClientProvider>,
    )
    await waitFor(() => expect(scrolls).toContain(pathOf(4)))
    // The user scrolls the pane with the wheel: the card moves, and the jump leaves it there
    const pane = document.querySelector<HTMLElement>('.diff-workspace')!
    fireEvent.wheel(pane, { deltaY: 4000 })
    shift = -4000
    await new Promise((resolve) => setTimeout(resolve, 300))
    expect(scrolls.filter((p) => p === pathOf(4))).toHaveLength(1)
    vi.restoreAllMocks()
  })

  it('jumps to a finding: lands on its zone, opens its details and flashes its lines', async () => {
    const scrolled: Element[] = []
    vi.spyOn(HTMLElement.prototype, 'scrollIntoView').mockImplementation(function (
      this: HTMLElement,
    ) {
      scrolled.push(this)
    })
    const blocker = diffMockFindings[0]
    const anchor = blocker.anchors[0]
    const { rerender } = setup()
    await waitForDiff(0)
    rerender(
      <QueryClientProvider client={client!}>
        <DiffWorkspace
          pr={DIFF_MOCK_PR}
          head={DIFF_MOCK_HEAD}
          onOpenFinding={vi.fn()}
          selectedFindingKey={blocker.key}
          reveal={{
            path: anchor.path,
            zone: `finding:${blocker.key}:0`,
            lines: { side: anchor.side, start: anchor.lines.start, end: anchor.lines.end },
            nonce: 2,
          }}
        />
      </QueryClientProvider>,
    )
    const zone = card(0).querySelector<HTMLElement>(`[data-zone="finding:${blocker.key}:0"]`)!
    await waitFor(() => expect(scrolled).toContain(zone))
    expect(zone.querySelector('details')).toHaveAttribute('open')
    await waitFor(() =>
      expect(rowWithText(card(0), addedLine(0, anchor.lines.end)).row).toHaveClass('flash'),
    )
    vi.restoreAllMocks()
  })

  it('waits for a slow-mounting editor to lay out its zones rather than giving up (FIX-31)', async () => {
    // The editor adds its view zones after the four seconds a jump used to wait for them
    editorDelay.ms = 4500
    const scrolled: Element[] = []
    vi.spyOn(HTMLElement.prototype, 'scrollIntoView').mockImplementation(function (
      this: HTMLElement,
    ) {
      scrolled.push(this)
    })
    const onRevealMissed = vi.fn()
    const blocker = diffMockFindings[0]
    const anchor = blocker.anchors[0]
    const { rerender } = setup()
    await waitForDiff(0)
    rerender(
      <QueryClientProvider client={client!}>
        <DiffWorkspace
          pr={DIFF_MOCK_PR}
          head={DIFF_MOCK_HEAD}
          onOpenFinding={vi.fn()}
          onRevealMissed={onRevealMissed}
          selectedFindingKey={blocker.key}
          reveal={{
            path: anchor.path,
            zone: `finding:${blocker.key}:0`,
            lines: { side: anchor.side, start: anchor.lines.start, end: anchor.lines.end },
            focus: true,
            nonce: 7,
          }}
        />
      </QueryClientProvider>,
    )
    await screen.findByTestId('focused-diff')
    const zone = () =>
      card(0).querySelector<HTMLElement>(`.diff-zone-host [data-zone="finding:${blocker.key}:0"]`)
    await waitFor(() => expect(zone()).not.toBeNull(), { timeout: 8000 })
    await waitFor(() => expect(scrolled).toContain(zone()))
    expect(card(0)).toHaveAttribute('data-ready', 'true')
    expect(onRevealMissed).not.toHaveBeenCalled()
    vi.restoreAllMocks()
  }, 15_000)

  it('shows revealed lines that sit in a collapsed run of unchanged lines (FIX-31)', async () => {
    vi.spyOn(HTMLElement.prototype, 'scrollIntoView').mockImplementation(() => {})
    const blocker = diffMockFindings[0]
    const at = blocker.anchors[0].lines.start
    // The finding's line, then thirty unchanged lines, which collapse past the first three
    const context = (k: number) => `        unchanged line ${at + k};`
    server.use(
      http.get('/api/prs/:n/diff', ({ request }) => {
        if (new URL(request.url).searchParams.get('path') !== pathOf(0)) return undefined
        return HttpResponse.json({
          ...diffMockFile(0).diff,
          hunks: [
            {
              baseStart: at,
              baseCount: 30,
              headStart: at,
              headCount: 31,
              section: 'public void process()',
              lines: [
                { kind: 'ADDED', headLine: at, text: '        int added = 1;' },
                ...Array.from({ length: 30 }, (_, k) => ({
                  kind: 'CONTEXT',
                  baseLine: at + k,
                  headLine: at + k + 1,
                  text: context(k + 1),
                })),
              ],
            },
          ],
        })
      }),
    )
    const { rerender } = setup()
    await waitForDiff(0)
    expect(within(card(0)).getByRole('button', { name: /Show \d+ unchanged lines/ })).toBeVisible()
    expect(within(card(0)).queryByText(context(12).trim())).toBeNull()
    rerender(
      <QueryClientProvider client={client!}>
        <DiffWorkspace
          pr={DIFF_MOCK_PR}
          head={DIFF_MOCK_HEAD}
          onOpenFinding={vi.fn()}
          selectedFindingKey={blocker.key}
          reveal={{
            path: pathOf(0),
            zone: `finding:${blocker.key}:0`,
            lines: { side: 'HEAD', start: at + 10, end: at + 14 },
            nonce: 8,
          }}
        />
      </QueryClientProvider>,
    )
    await waitFor(() => expect(rowWithText(card(0), context(12)).row).toHaveClass('flash'))
    vi.restoreAllMocks()
  })

  it('reveals lines that have no zone, such as a proposal’s evidence, by the lines (T6-4)', async () => {
    const scrolled: Element[] = []
    vi.spyOn(HTMLElement.prototype, 'scrollIntoView').mockImplementation(function (
      this: HTMLElement,
    ) {
      scrolled.push(this)
    })
    const onRevealMissed = vi.fn()
    const anchor = diffMockFindings[0].anchors[0]
    const { rerender } = setup()
    await waitForDiff(0)
    rerender(
      <QueryClientProvider client={client!}>
        <DiffWorkspace
          pr={DIFF_MOCK_PR}
          head={DIFF_MOCK_HEAD}
          onOpenFinding={vi.fn()}
          onRevealMissed={onRevealMissed}
          reveal={{
            path: anchor.path,
            lines: { side: anchor.side, start: anchor.lines.end, end: anchor.lines.end },
            nonce: 9,
          }}
        />
      </QueryClientProvider>,
    )
    const { row } = rowWithText(card(0), addedLine(0, anchor.lines.end))
    await waitFor(() => expect(row).toHaveClass('flash'))
    await waitFor(() => expect(scrolled).toContain(row))
    expect(onRevealMissed).not.toHaveBeenCalled()
    vi.restoreAllMocks()
  })

  it("ends a jump still waiting for its file at the user's own input: no pull back, no miss (F31-2)", async () => {
    editorDelay.ms = 1500
    const scrolled: Element[] = []
    vi.spyOn(HTMLElement.prototype, 'scrollIntoView').mockImplementation(function (
      this: HTMLElement,
    ) {
      scrolled.push(this)
    })
    const onRevealMissed = vi.fn()
    const blocker = diffMockFindings[0]
    const anchor = blocker.anchors[0]
    const { rerender } = setup()
    await waitForDiff(0)
    rerender(
      <QueryClientProvider client={client!}>
        <DiffWorkspace
          pr={DIFF_MOCK_PR}
          head={DIFF_MOCK_HEAD}
          onOpenFinding={vi.fn()}
          onRevealMissed={onRevealMissed}
          selectedFindingKey={blocker.key}
          reveal={{
            path: anchor.path,
            zone: `finding:${blocker.key}:0`,
            lines: { side: anchor.side, start: anchor.lines.start, end: anchor.lines.end },
            focus: true,
            nonce: 10,
          }}
        />
      </QueryClientProvider>,
    )
    await screen.findByTestId('focused-diff')
    // The user scrolls away while the editor is still laying out its zones
    fireEvent.wheel(document.querySelector<HTMLElement>('.diff-workspace')!, { deltaY: 800 })
    const zone = () =>
      card(0).querySelector<HTMLElement>(`.diff-zone-host [data-zone="finding:${blocker.key}:0"]`)
    await waitFor(() => expect(zone()).not.toBeNull(), { timeout: 5000 })
    await new Promise((resolve) => setTimeout(resolve, 100))
    expect(scrolled).not.toContain(zone())
    expect(onRevealMissed).not.toHaveBeenCalled()
    vi.restoreAllMocks()
  }, 15_000)

  it('does not land on an editor zone with no box: it waits for one, and says when none comes (F31-1)', async () => {
    editorDelay.ms = 10
    editorUnboxed.ms = 600
    const scrolled: Element[] = []
    vi.spyOn(HTMLElement.prototype, 'scrollIntoView').mockImplementation(function (
      this: HTMLElement,
    ) {
      scrolled.push(this)
    })
    const onRevealMissed = vi.fn()
    const blocker = diffMockFindings[0]
    const anchor = blocker.anchors[0]
    const jump = (nonce: number) => (
      <QueryClientProvider client={client!}>
        <DiffWorkspace
          pr={DIFF_MOCK_PR}
          head={DIFF_MOCK_HEAD}
          onOpenFinding={vi.fn()}
          onRevealMissed={onRevealMissed}
          selectedFindingKey={blocker.key}
          reveal={{
            path: anchor.path,
            zone: `finding:${blocker.key}:0`,
            lines: { side: anchor.side, start: anchor.lines.start, end: anchor.lines.end },
            focus: true,
            nonce,
          }}
        />
      </QueryClientProvider>
    )
    const { rerender } = setup()
    await waitForDiff(0)
    rerender(jump(11))
    const zone = () =>
      card(0).querySelector<HTMLElement>(`.diff-zone-host [data-zone="finding:${blocker.key}:0"]`)
    await waitFor(() => expect(zone()).not.toBeNull())
    // No box yet: not landed
    await new Promise((resolve) => setTimeout(resolve, 300))
    expect(scrolled).not.toContain(zone())
    // Its box comes: landed
    await waitFor(() => expect(scrolled).toContain(zone()), { timeout: 3000 })
    expect(onRevealMissed).not.toHaveBeenCalled()
    vi.restoreAllMocks()
  }, 15_000)

  it('says an editor zone that never gets a box could not be shown (F31-1)', async () => {
    editorDelay.ms = 10
    editorUnboxed.ms = -1
    vi.spyOn(HTMLElement.prototype, 'scrollIntoView').mockImplementation(() => {})
    const onRevealMissed = vi.fn()
    const blocker = diffMockFindings[0]
    const anchor = blocker.anchors[0]
    const { rerender } = setup()
    await waitForDiff(0)
    rerender(
      <QueryClientProvider client={client!}>
        <DiffWorkspace
          pr={DIFF_MOCK_PR}
          head={DIFF_MOCK_HEAD}
          onOpenFinding={vi.fn()}
          onRevealMissed={onRevealMissed}
          selectedFindingKey={blocker.key}
          reveal={{
            path: anchor.path,
            zone: `finding:${blocker.key}:0`,
            lines: { side: anchor.side, start: anchor.lines.start, end: anchor.lines.end },
            focus: true,
            nonce: 12,
          }}
        />
      </QueryClientProvider>,
    )
    await waitFor(() => expect(onRevealMissed).toHaveBeenCalled(), { timeout: 6000 })
    vi.restoreAllMocks()
  }, 15_000)

  it('says when a jump cannot land, for a file not in the diff', async () => {
    const onRevealMissed = vi.fn()
    setup({ onRevealMissed, reveal: { path: 'not/in/this/Diff.java', nonce: 3 } })
    await cards()
    await waitFor(() =>
      expect(onRevealMissed).toHaveBeenCalledWith(
        expect.objectContaining({ path: 'not/in/this/Diff.java' }),
      ),
    )
  })

  it('selects a finding in the right pane when its zone takes focus', async () => {
    const { onOpenFinding } = setup()
    await waitForDiff(0)
    const title = within(card(0)).getByRole('button', { name: diffMockFindings[0].title })
    fireEvent.focus(title)
    expect(onOpenFinding).toHaveBeenCalledWith(diffMockFindings[0].key, 'diff')
  })
})

/** The path of the file stacked at a position. */
function stackedPath(position: number): string {
  const files = Array.from({ length: DIFF_MOCK_FILE_COUNT }, (_, i) => diffMockFile(i).changed)
  return filesInTreeOrder(buildTree(files))[position].path
}
