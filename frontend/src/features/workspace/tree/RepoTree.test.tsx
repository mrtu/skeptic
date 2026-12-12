import { act, fireEvent, screen, waitFor, within } from '@testing-library/react'
import { http, HttpResponse } from 'msw'
import { setupServer } from 'msw/node'
import { afterAll, afterEach, beforeAll, beforeEach, describe, expect, it, vi } from 'vitest'
import {
  DIFF_MOCK_FILE_COUNT,
  DIFF_MOCK_HEAD,
  HOSTILE_PATH,
  diffMockFile,
} from '../../../mocks/diff'
import { treeHandlers } from '../../../mocks/tree'
import { renderWithQueries } from '../../diff/testing'
import { COLLAPSED_CACHE_MS, treeKeys } from './api'
import type { ChangedFile } from './model'
import { RepoTree, type RepoTreeProps } from './RepoTree'

const server = setupServer(...treeHandlers)
// Keyed by id: with two servers listening, MSW reports a request to each listener
const seen = new Set<string>()
const listed: string[] = []
server.events.on('request:start', ({ request, requestId }) => {
  const url = new URL(request.url)
  if (seen.has(requestId) || !url.pathname.endsWith('/tree')) return
  seen.add(requestId)
  listed.push(url.searchParams.get('path') ?? '')
})

beforeAll(() => server.listen({ onUnhandledRequest: 'error' }))
beforeEach(() => {
  listed.length = 0
  seen.clear()
})
afterEach(() => {
  server.resetHandlers()
  vi.useRealTimers()
  vi.restoreAllMocks()
})
afterAll(() => server.close())

const CHANGED: ChangedFile[] = Array.from(
  { length: DIFF_MOCK_FILE_COUNT },
  (_, i) => diffMockFile(i).changed,
)
const DELETED = CHANGED[13]
const RENAMED = CHANGED[21]

function setup(props: Partial<RepoTreeProps> = {}) {
  const onOpen = vi.fn()
  const result = renderWithQueries(
    <div className="repo-tree-scroll">
      <RepoTree sha={DIFF_MOCK_HEAD} changed={CHANGED} onOpen={onOpen} label="Files" {...props} />
    </div>,
  )
  return { onOpen, ...result }
}

function tree() {
  return screen.getByRole('tree', { name: 'Files' })
}

/** The tree item of a path. Paths are compared, never put in a selector. */
function item(path: string): HTMLElement {
  const found = [...tree().querySelectorAll<HTMLElement>('[role="treeitem"]')].find(
    (el) => el.dataset.path === path,
  )
  if (!found) throw new Error(`No tree item ${path}`)
  return found
}

function maybeItem(path: string): HTMLElement | undefined {
  return [...tree().querySelectorAll<HTMLElement>('[role="treeitem"]')].find(
    (el) => el.dataset.path === path,
  )
}

const row = (path: string) => item(path).querySelector<HTMLElement>(':scope > .tree-row')!

describe('the whole repository (P5)', () => {
  it('lists the root, and a folder only when it opens', async () => {
    setup()
    await waitFor(() => expect(maybeItem('opal')).toBeDefined())
    // opal holds no change: closed, not listed
    expect(item('opal')).toHaveAttribute('aria-expanded', 'false')
    expect(listed).not.toContain('opal')
    expect(maybeItem('opal/src')).toBeUndefined()

    fireEvent.click(row('opal'))
    await waitFor(() => expect(maybeItem('opal/src')).toBeDefined())
    expect(listed).toContain('opal')
    expect(item('opal')).toHaveAttribute('aria-expanded', 'true')
  })

  it('opens the folders on the path to a changed file and marks the changed files', async () => {
    setup()
    const path = CHANGED[0].path
    const repository =
      'polymon/src/main/java/io/netspring/polymon/experiments/ExperimentRepository.java'
    await waitFor(() => expect(maybeItem(repository)).toBeDefined())
    for (const dir of ['polymon', 'polymon/src', 'polymon/src/main']) {
      expect(item(dir)).toHaveAttribute('aria-expanded', 'true')
    }
    // A changed file: its change dot and its count (the list's count before the findings arrive)
    const changed = item(path)
    expect(within(changed).getByRole('img', { name: 'modified' })).toBeInTheDocument()
    // An unchanged file beside it: no dot
    const unchanged = item(repository)
    expect(unchanged).not.toHaveClass('tree-changed')
    expect(within(unchanged).queryByRole('img', { name: 'modified' })).toBeNull()
    // The viewed mark
    expect(within(item(CHANGED[4].path)).getByRole('img', { name: 'viewed' })).toBeInTheDocument()
  })

  it('shows the findings count with the worst severity', async () => {
    setup({
      badges: new Map([
        [CHANGED[0].path, [{ kind: 'finding', count: 2, worst: 'BLOCKER', tone: 'danger' }]],
      ]),
    })
    await waitFor(() => expect(maybeItem(CHANGED[0].path)).toBeDefined())
    const count = within(item(CHANGED[0].path)).getByLabelText('2 findings')
    expect(count).toHaveClass('sk-tone-danger')
  })

  it('shows a badge per kind through the annotation registry, and names them in the tooltip (REF-3)', async () => {
    setup({
      badges: new Map([
        [
          CHANGED[0].path,
          [
            { kind: 'finding', count: 1, worst: 'NIT', tone: 'neutral' },
            { kind: 'hint', count: 3, tone: 'accent' },
            { kind: 'github-thread', count: 2, tone: 'attention' },
            { kind: 'signal', count: 4, tone: 'neutral' },
            { kind: 'from-the-future', count: 1, tone: 'neutral' },
          ],
        ],
      ]),
    })
    await waitFor(() => expect(maybeItem(CHANGED[0].path)).toBeDefined())
    const row = within(item(CHANGED[0].path))
    expect(row.getByLabelText('1 finding')).toHaveClass('sk-tone-neutral')
    expect(row.getByRole('img', { name: '3 hints' })).toHaveClass('tree-ann-dot', 'sk-tone-accent')
    expect(row.getByRole('img', { name: '2 github threads' })).toHaveTextContent('2')
    // Signals and unknown kinds have no tree badge
    expect(row.queryByRole('img', { name: /signals|future/ })).toBeNull()
    // The list's own count gives way to the badges
    expect(item(CHANGED[0].path).querySelectorAll('.tree-findings')).toHaveLength(1)
    expect(item(CHANGED[0].path).title).toContain('3 hints')
  })

  it('places a deleted file where it was, and a folder that only held deleted files', async () => {
    const gone: ChangedFile = {
      path: 'legacy/OldService.java',
      change: 'DELETED',
      additions: 0,
      deletions: 12,
      binary: false,
      viewed: false,
    }
    setup({ changed: [...CHANGED, gone] })
    await waitFor(() => expect(maybeItem(DELETED.path)).toBeDefined())
    expect(item(DELETED.path)).toHaveClass('tree-change-deleted')
    expect(within(item(DELETED.path)).getByRole('img', { name: 'deleted' })).toBeInTheDocument()
    // Not at the head: the app answers 404 for its folder, and the PR places the file there
    await waitFor(() => expect(maybeItem(gone.path)).toBeDefined())
    expect(item('legacy')).toHaveAttribute('aria-expanded', 'true')
    // A renamed file sits at its new path
    expect(within(item(RENAMED.path)).getByRole('img', { name: 'renamed' })).toBeInTheDocument()
  })

  it('drops a folder from the cache once it has been closed for a minute', async () => {
    const { client } = setup()
    await waitFor(() => expect(maybeItem('opal')).toBeDefined())
    fireEvent.click(row('opal'))
    await waitFor(() => expect(maybeItem('opal/src')).toBeDefined())
    expect(client.getQueryData(treeKeys.listing(DIFF_MOCK_HEAD, 'opal'))).toBeDefined()

    vi.useFakeTimers()
    fireEvent.click(row('opal'))
    expect(maybeItem('opal/src')).toBeUndefined()
    act(() => vi.advanceTimersByTime(COLLAPSED_CACHE_MS - 1000))
    expect(client.getQueryData(treeKeys.listing(DIFF_MOCK_HEAD, 'opal'))).toBeDefined()
    act(() => vi.advanceTimersByTime(2000))
    expect(client.getQueryData(treeKeys.listing(DIFF_MOCK_HEAD, 'opal'))).toBeUndefined()
    vi.useRealTimers()

    // Opening it again asks again
    listed.length = 0
    fireEvent.click(row('opal'))
    await waitFor(() => expect(maybeItem('opal/src')).toBeDefined())
    expect(listed).toEqual(['opal'])
  })

  it('says when the repository cannot be listed', async () => {
    server.use(http.get('/api/code/:sha/tree', () => new HttpResponse(null, { status: 500 })))
    setup({ changed: [] })
    expect(await screen.findByText(/Could not list the repository/)).toBeInTheDocument()
  })
})

describe('changed only', () => {
  it('shows the PR files alone, folds single folders, and lists nothing', async () => {
    setup({ changedOnly: true })
    const path = CHANGED[0].path
    await waitFor(() => expect(maybeItem(path)).toBeDefined())
    expect(listed).toEqual([])
    expect(maybeItem('opal')).toBeUndefined()
    expect(maybeItem('README.md')).toBeUndefined()
    // polymon/src holds main and test: the chain below main folds to one row
    const folded = item('polymon/src/main/java/io/netspring/polymon')
    expect(folded.querySelector('.tree-name')).toHaveTextContent('main/java/io/netspring/polymon')
    const files = tree().querySelectorAll('[role="treeitem"][aria-selected]')
    expect(files).toHaveLength(DIFF_MOCK_FILE_COUNT)
  })
})

describe('keyboard (WAI-ARIA tree)', () => {
  it('moves with the arrows, opens and closes folders, and opens a file with Enter', async () => {
    const { onOpen } = setup()
    await waitFor(() => expect(maybeItem('opal')).toBeDefined())
    const first = tree().querySelector<HTMLElement>('[role="treeitem"]')!
    // One tab stop
    expect(tree().querySelectorAll('[tabindex="0"]')).toHaveLength(1)
    first.focus()
    expect(first.dataset.path).toBe('common')

    fireEvent.keyDown(first, { key: 'ArrowDown' })
    expect(document.activeElement).not.toBe(first)
    expect((document.activeElement as HTMLElement).getAttribute('aria-level')).toBe('2')

    // opal: closed. Right opens it, Right again goes in, Left goes back out, Left closes it
    item('opal').focus()
    fireEvent.keyDown(item('opal'), { key: 'ArrowRight' })
    await waitFor(() => expect(maybeItem('opal/src')).toBeDefined())
    fireEvent.keyDown(item('opal'), { key: 'ArrowRight' })
    expect(document.activeElement).toBe(item('opal/src'))
    fireEvent.keyDown(item('opal/src'), { key: 'ArrowLeft' })
    expect(document.activeElement).toBe(item('opal'))
    fireEvent.keyDown(item('opal'), { key: 'ArrowLeft' })
    expect(item('opal')).toHaveAttribute('aria-expanded', 'false')

    // Enter on a file opens it
    item('README.md').focus()
    fireEvent.keyDown(item('README.md'), { key: 'Enter' })
    expect(onOpen).toHaveBeenCalledWith(
      expect.objectContaining({ path: 'README.md', kind: 'FILE' }),
    )
    expect(item('README.md')).toHaveAttribute('tabindex', '0')
  })
})

describe('selection', () => {
  it('scrolls to the selected file only when it is out of view (P9)', async () => {
    const scrolled = vi.fn()
    vi.spyOn(HTMLElement.prototype, 'scrollIntoView').mockImplementation(scrolled)
    const inView = { top: 10, bottom: 34 }
    const outOfView = { top: 900, bottom: 924 }
    let where = inView
    vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockImplementation(function (
      this: HTMLElement,
    ) {
      const box = this.classList.contains('repo-tree-scroll') ? { top: 0, bottom: 600 } : where
      return {
        ...box,
        left: 0,
        right: 100,
        width: 100,
        height: box.bottom - box.top,
        x: 0,
        y: box.top,
        toJSON: () => box,
      } as DOMRect
    })
    const { rerender, client } = setup({ selectedPath: CHANGED[0].path })
    const { QueryClientProvider } = await import('@tanstack/react-query')
    await waitFor(() => expect(maybeItem(CHANGED[1].path)).toBeDefined())
    const rerenderAt = (selectedPath: string) =>
      rerender(
        <QueryClientProvider client={client}>
          <div className="repo-tree-scroll">
            <RepoTree
              sha={DIFF_MOCK_HEAD}
              changed={CHANGED}
              onOpen={vi.fn()}
              label="Files"
              selectedPath={selectedPath}
            />
          </div>
        </QueryClientProvider>,
      )
    scrolled.mockClear()
    rerenderAt(CHANGED[1].path)
    expect(item(CHANGED[1].path)).toHaveAttribute('aria-selected', 'true')
    expect(scrolled).not.toHaveBeenCalled()

    where = outOfView
    rerenderAt(CHANGED[2].path)
    expect(scrolled).toHaveBeenCalledTimes(1)
  })
})

describe('untrusted names', () => {
  it('shows hostile names as text, with bidi controls shown and not applied', async () => {
    setup()
    await waitFor(() => expect(maybeItem('docs/notes\u202Etxt.java')).toBeDefined())
    const hostile = item(HOSTILE_PATH)
    expect(hostile.querySelector('img, script')).toBeNull()
    expect(within(hostile).getByText('<img src=x onerror=alert(1)>.md')).toBeInTheDocument()

    const bidi = item('docs/notes‮txt.java')
    expect(bidi.querySelector('.tree-name')!.textContent).toBe('notes⟨U+202E⟩txt.java')
    expect(tree().textContent).not.toContain('‮')
  })
})

// Wave UXb review, U8-2 and the nested Try again
describe('selections the tree did not make', () => {
  const REPOSITORY =
    'polymon/src/main/java/io/netspring/polymon/experiments/ExperimentRepository.java'

  function outOfView() {
    vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockImplementation(function (
      this: HTMLElement,
    ) {
      const box = this.classList.contains('repo-tree-scroll')
        ? { top: 0, bottom: 600 }
        : { top: 900, bottom: 924 }
      return { ...box, left: 0, right: 100, width: 100, height: 24, x: 0, y: box.top } as DOMRect
    })
  }

  it('scrolls to a selection from the URL once its row is listed', async () => {
    const scrolled: string[] = []
    vi.spyOn(HTMLElement.prototype, 'scrollIntoView').mockImplementation(function (
      this: HTMLElement,
    ) {
      scrolled.push(this.closest<HTMLElement>('[role="treeitem"]')?.dataset.path ?? '')
    })
    outOfView()
    setup({ selectedPath: REPOSITORY })
    await waitFor(() => expect(scrolled).toContain(REPOSITORY))
  })

  it('keeps a folder the user closed closed when scrolling the diff selects a file in it', async () => {
    const { rerender, client } = setup({ selectedPath: CHANGED[0].path })
    const { QueryClientProvider } = await import('@tanstack/react-query')
    const folder = CHANGED[0].path.slice(0, CHANGED[0].path.lastIndexOf('/'))
    await waitFor(() => expect(maybeItem(CHANGED[0].path)).toBeDefined())
    fireEvent.click(row(folder))
    expect(item(folder)).toHaveAttribute('aria-expanded', 'false')
    const at = (selectedPath: string, followingScroll: boolean) =>
      rerender(
        <QueryClientProvider client={client}>
          <div className="repo-tree-scroll">
            <RepoTree
              sha={DIFF_MOCK_HEAD}
              changed={CHANGED}
              onOpen={vi.fn()}
              label="Files"
              selectedPath={selectedPath}
              followingScroll={followingScroll}
            />
          </div>
        </QueryClientProvider>,
      )
    const [, second, third] = CHANGED.filter((c) => c.path.startsWith(`${folder}/`))
    at(second.path, true)
    expect(item(folder)).toHaveAttribute('aria-expanded', 'false')
    // A jump opens it
    at(third.path, false)
    expect(item(folder)).toHaveAttribute('aria-expanded', 'true')
  })

  it('Enter on a folder’s Try again tries again, and leaves the folder open', async () => {
    const folder = 'polymon/src/main/java/io/netspring/polymon/experiments'
    server.use(
      http.get('/api/code/:sha/tree', ({ request }) =>
        new URL(request.url).searchParams.get('path') === folder
          ? new HttpResponse(null, { status: 500 })
          : undefined,
      ),
    )
    setup()
    const retry = await within(await waitFor(() => item(folder))).findByRole('button', {
      name: 'Try again',
    })
    const before = listed.filter((p) => p === folder).length
    act(() => retry.focus())
    fireEvent.keyDown(retry, { key: 'Enter' })
    expect(item(folder)).toHaveAttribute('aria-expanded', 'true')
    fireEvent.click(retry)
    await waitFor(() => expect(listed.filter((p) => p === folder).length).toBeGreaterThan(before))
  })
})
