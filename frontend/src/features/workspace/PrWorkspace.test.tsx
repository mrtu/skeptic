// The PR workspace mounted through its route, with the real diff, tree and findings pane (UX §1.1, P9). Monaco
// cannot run in happy-dom: the focused diff and the read-only editor are stand-ins. The mocks are the app's
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import {
  createMemoryHistory,
  createRootRoute,
  createRoute,
  createRouter,
  Outlet,
  RouterProvider,
  type AnyRoute,
} from '@tanstack/react-router'
import { act, cleanup, fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import {
  DIFF_MOCK_PR,
  HOSTILE_MARKDOWN,
  diffMockFile,
  diffMockFindings,
  resetDiffMocks,
} from '../../mocks/diff'
import { TREE_MOCK_UNCHANGED_FILE } from '../../mocks/tree'
import { FakeIntersectionObserver } from '../diff/testing'
import type { CodeEditorProps } from '../code/components/CodeEditor'

vi.mock('../diff/components/FocusedDiff', () => ({
  default: () => <div data-testid="focused-diff" />,
}))
vi.mock('../code/components/CodeEditor', () => ({
  default: (props: CodeEditorProps) => (
    <div data-testid="code-editor" data-path={props.path} data-line={props.line} />
  ),
}))

const { Route: PrRoute } = await import('../../routes/prs.$number')

const pathOf = (index: number) => diffMockFile(index).changed.path
const BLOCKER = diffMockFindings[0]
const REMOVED_GUARD = diffMockFindings[2]

let scrolled: Element[] = []

beforeEach(() => {
  window.localStorage.clear()
  vi.stubGlobal('IntersectionObserver', FakeIntersectionObserver)
  FakeIntersectionObserver.revealOnObserve = true
  scrolled = []
  vi.spyOn(HTMLElement.prototype, 'scrollIntoView').mockImplementation(function (
    this: HTMLElement,
  ) {
    scrolled.push(this)
  })
})
afterEach(() => {
  FakeIntersectionObserver.reset()
  vi.unstubAllGlobals()
  vi.restoreAllMocks()
  resetDiffMocks()
})

function mount(at = `/prs/${DIFF_MOCK_PR}`) {
  const root = createRootRoute({ component: () => <Outlet /> })
  const pr = PrRoute.update({
    id: '/prs/$number',
    path: '/prs/$number',
    getParentRoute: () => root,
  } as never) as unknown as AnyRoute
  const code = createRoute({
    getParentRoute: () => root,
    path: '/code/$sha/$',
    component: () => <div data-testid="code-screen" />,
  })
  const history = createMemoryHistory({ initialEntries: [at] })
  const router = createRouter({ routeTree: root.addChildren([pr, code]), history })
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  render(
    <QueryClientProvider client={client}>
      <RouterProvider router={router} />
    </QueryClientProvider>,
  )
  return { router, history }
}

const search = (router: ReturnType<typeof mount>['router']) =>
  router.state.location.search as Record<string, unknown>

function tree() {
  return screen.getByRole('tree', { name: 'Files' })
}

function treeItem(path: string): HTMLElement | undefined {
  return [...tree().querySelectorAll<HTMLElement>('[role="treeitem"]')].find(
    (el) => el.dataset.path === path,
  )
}

function card(path: string): HTMLElement | undefined {
  return [...document.querySelectorAll<HTMLElement>('section.file-diff')].find(
    (el) => el.dataset.path === path,
  )
}

const findingsPanel = () => screen.getByRole('tabpanel')

async function loaded() {
  await waitFor(() => expect(document.querySelectorAll('section.file-diff').length).toBe(40))
  await waitFor(() => expect(treeItem(pathOf(12))).toBeDefined())
  await within(findingsPanel()).findByText(BLOCKER.title)
}

describe('the tree and the diff in sync (P9)', () => {
  it('a click on a file in the tree jumps the diff to it, focuses it, and keeps it in the URL', async () => {
    const { router } = mount()
    await loaded()
    fireEvent.click(treeItem(pathOf(12))!.querySelector('.tree-row')!)

    await waitFor(() => expect(search(router).file).toBe(pathOf(12)))
    await waitFor(() => expect(scrolled).toContain(card(pathOf(12))))
    expect(document.activeElement).toBe(card(pathOf(12))!.querySelector('.file-diff-header'))
    expect(treeItem(pathOf(12))).toHaveAttribute('aria-selected', 'true')
    // And focuses it: the editor, with code navigation (S2)
    expect(await within(card(pathOf(12))!).findByTestId('focused-diff')).toBeInTheDocument()
  })

  it('scrolling the diff selects the topmost file, without scrolling the tree while it is in view', async () => {
    vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockImplementation(
      () => ({ top: 10, bottom: 30, left: 0, right: 100, width: 100, height: 20 }) as DOMRect,
    )
    mount()
    await loaded()
    scrolled = []

    FakeIntersectionObserver.hide()
    FakeIntersectionObserver.reveal((el) => el.getAttribute('data-path') === pathOf(12))

    await waitFor(() => expect(treeItem(pathOf(12))).toHaveAttribute('aria-selected', 'true'))
    // The item was in the tree's view: the tree stayed where it was, and so did the diff
    expect(scrolled.filter((el) => el.closest('[role="tree"]'))).toEqual([])
    expect(scrolled.filter((el) => el.closest('.diff-workspace'))).toEqual([])
  })

  it('scrolls the tree when the file the diff shows is out of its view', async () => {
    vi.spyOn(HTMLElement.prototype, 'getBoundingClientRect').mockImplementation(function (
      this: HTMLElement,
    ) {
      const box = this.classList.contains('repo-tree-scroll')
        ? { top: 0, bottom: 300 }
        : { top: 900, bottom: 924 }
      return { ...box, left: 0, right: 100, width: 100, height: 24 } as DOMRect
    })
    mount()
    await loaded()
    scrolled = []
    FakeIntersectionObserver.hide()
    FakeIntersectionObserver.reveal((el) => el.getAttribute('data-path') === pathOf(12))
    await waitFor(() =>
      expect(scrolled).toContain(treeItem(pathOf(12))!.querySelector('.tree-row')),
    )
  })
})

describe('findings and the diff in sync (P9)', () => {
  it('a click on a finding jumps to its lines, opens its zone and flashes them', async () => {
    const { router } = mount()
    await loaded()
    fireEvent.click(within(findingsPanel()).getByRole('button', { name: /Removed guard/ }))

    await waitFor(() => expect(search(router).finding).toBe(REMOVED_GUARD.key))
    const zone = () =>
      card(REMOVED_GUARD.anchors[0].path)!.querySelector<HTMLElement>(
        `[data-zone="finding:${REMOVED_GUARD.key}:0"]`,
      )
    await waitFor(() => expect(scrolled).toContain(zone()))
    expect(zone()).toHaveClass('selected')
    expect(zone()!.querySelector('details')).toHaveAttribute('open')
    await waitFor(() =>
      expect(card(REMOVED_GUARD.anchors[0].path)!.querySelector('tr.flash')).not.toBeNull(),
    )
    // The tree follows the finding's file
    expect(treeItem(REMOVED_GUARD.anchors[0].path)).toHaveAttribute('aria-selected', 'true')
    // Its detail is open in the pane, with its actions
    expect(within(findingsPanel()).getByRole('region', { name: 'Edit finding' })).toBeTruthy()
  })

  it('a link to a finding lands on it, and back and forward walk the selection', async () => {
    const { router, history } = mount(`/prs/${DIFF_MOCK_PR}?finding=${BLOCKER.key}`)
    await loaded()
    const zoneOf = (key: string, path: string) =>
      card(path)!.querySelector<HTMLElement>(`[data-zone="finding:${key}:0"]`)
    await waitFor(() => expect(scrolled).toContain(zoneOf(BLOCKER.key, pathOf(0))))

    fireEvent.click(within(findingsPanel()).getByRole('button', { name: /Removed guard/ }))
    await waitFor(() => expect(search(router).finding).toBe(REMOVED_GUARD.key))

    scrolled = []
    act(() => history.back())
    await waitFor(() => expect(search(router).finding).toBe(BLOCKER.key))
    await waitFor(() => expect(scrolled).toContain(zoneOf(BLOCKER.key, pathOf(0))))
    expect(
      within(findingsPanel()).getByRole('button', { name: /Missing org scope/ }),
    ).toHaveAttribute('aria-expanded', 'true')

    act(() => history.forward())
    await waitFor(() => expect(search(router).finding).toBe(REMOVED_GUARD.key))
  })

  it('a link to a finding by its review file id, as the live trace links it, lands on it (UX-7)', async () => {
    mount(`/prs/${DIFF_MOCK_PR}?finding=${REMOVED_GUARD.fileId}`)
    await loaded()
    const zone = () =>
      card(REMOVED_GUARD.anchors[0].path)!.querySelector<HTMLElement>(
        `[data-zone="finding:${REMOVED_GUARD.key}:0"]`,
      )
    await waitFor(() => expect(scrolled).toContain(zone()))
    expect(zone()).toHaveClass('selected')
    expect(within(findingsPanel()).getByRole('button', { name: /Removed guard/ })).toHaveAttribute(
      'aria-expanded',
      'true',
    )
  })

  it('focusing a zone in the diff selects its finding in the pane, without moving the diff', async () => {
    const { router } = mount()
    await loaded()
    const title = within(card(pathOf(0))!).getByRole('button', { name: BLOCKER.title })
    scrolled = []
    fireEvent.focus(title)
    await waitFor(() => expect(search(router).finding).toBe(BLOCKER.key))
    expect(scrolled.filter((el) => el.closest('.diff-workspace'))).toEqual([])
  })

  it('says when a finding has no place in the diff, and opens its file read-only', async () => {
    const { router } = mount('/prs/18287')
    await within(await screen.findByRole('tabpanel')).findByText('Potential SQL injection')
    fireEvent.click(
      within(findingsPanel()).getByRole('button', { name: /Potential SQL injection/ }),
    )
    expect(
      await within(findingsPanel()).findByText(/in a file this PR does not change/),
    ).toBeInTheDocument()
    fireEvent.click(
      within(findingsPanel()).getByRole('link', {
        name: 'Open the file: QueryBuilder.java:45-48',
      }),
    )
    await waitFor(() => expect(search(router).file).toBe('polymon/db/QueryBuilder.java'))
    expect(search(router).line).toBe(45)
    const editor = await screen.findByTestId('code-editor')
    expect(editor.dataset.path).toBe('polymon/db/QueryBuilder.java')
    expect(editor.dataset.line).toBe('45')
  })
})

describe('a file the PR does not change', () => {
  it('opens read-only in the centre with a bar, and Back to diff returns', async () => {
    const { router } = mount()
    await loaded()
    await waitFor(() => expect(treeItem(TREE_MOCK_UNCHANGED_FILE)).toBeDefined())
    fireEvent.click(treeItem(TREE_MOCK_UNCHANGED_FILE)!.querySelector('.tree-row')!)

    const view = await screen.findByRole('region', { name: /not changed in this PR/ })
    expect(within(view).getByRole('status')).toHaveTextContent('Not changed in this PR')
    expect((await within(view).findByTestId('code-editor')).dataset.path).toBe(
      TREE_MOCK_UNCHANGED_FILE,
    )
    expect(search(router).file).toBe(TREE_MOCK_UNCHANGED_FILE)
    expect(document.querySelector('.ws-diff')).toHaveAttribute('hidden')
    expect(treeItem(TREE_MOCK_UNCHANGED_FILE)).toHaveAttribute('aria-selected', 'true')

    fireEvent.click(within(view).getByRole('button', { name: 'Back to diff' }))
    await waitFor(() => expect(search(router).file).toBeUndefined())
    expect(screen.queryByRole('region', { name: /not changed in this PR/ })).toBeNull()
    expect(document.querySelector('.ws-diff')).not.toHaveAttribute('hidden')
  })
})

describe('shortcuts (UX §1.7)', () => {
  const press = (key: string) => fireEvent.keyDown(document.body, { key })

  it('n and p walk the findings, j and k the files, [ and ] fold the panes, 2 to 4 show the Review, Flow and Symbol tabs', async () => {
    const { router } = mount()
    await loaded()
    press('n')
    await waitFor(() => expect(search(router).finding).toBe(BLOCKER.key))
    press('n')
    await waitFor(() => expect(search(router).finding).toBe(diffMockFindings[1].key))
    press('p')
    await waitFor(() => expect(search(router).finding).toBe(BLOCKER.key))

    press('j')
    await waitFor(() => expect(search(router).file).toBeDefined())
    const first = search(router).file
    press('j')
    await waitFor(() => expect(search(router).file).not.toBe(first))

    press('[')
    await waitFor(() => expect(screen.queryByRole('tree')).toBeNull())
    press('[')
    expect(await screen.findByRole('tree')).toBeInTheDocument()
    press(']')
    await waitFor(() => expect(screen.queryByRole('tablist')).toBeNull())
    press(']')
    await screen.findByRole('tablist')

    press('2')
    expect(await screen.findByRole('tab', { name: 'Review', selected: true })).toBeTruthy()
    // The Flow tab (UI-8) sits before Symbol, as DESIGN §11.2 draws them
    press('3')
    expect(await screen.findByRole('tab', { name: 'Flow', selected: true })).toBeTruthy()
    press('4')
    expect(await screen.findByRole('tab', { name: 'Symbol', selected: true })).toBeTruthy()
    await waitFor(() => expect(search(router).tab).toBe('symbol'))
  })

  it('j, k, n, p and a focused zone replace the URL, so one Back leaves the steps (U8-4)', async () => {
    const { router, history } = mount()
    await loaded()
    const entries = history.length
    press('j')
    await waitFor(() => expect(search(router).file).toBeDefined())
    const first = search(router).file
    press('j')
    await waitFor(() => expect(search(router).file).not.toBe(first))
    press('k')
    press('n')
    await waitFor(() => expect(search(router).finding).toBe(BLOCKER.key))
    press('n')
    await waitFor(() => expect(search(router).finding).toBe(diffMockFindings[1].key))
    fireEvent.focus(within(card(pathOf(0))!).getByRole('button', { name: BLOCKER.title }))
    await waitFor(() => expect(search(router).finding).toBe(BLOCKER.key))
    expect(history.length).toBe(entries)
  })

  it('v marks the current file viewed', async () => {
    mount()
    await loaded()
    fireEvent.click(treeItem(pathOf(12))!.querySelector('.tree-row')!)
    await waitFor(() => expect(treeItem(pathOf(12))).toHaveAttribute('aria-selected', 'true'))
    press('v')
    await waitFor(() =>
      expect(within(card(pathOf(12))!).getByRole('checkbox', { name: 'Viewed' })).toBeChecked(),
    )
  })
})

describe('untrusted text', () => {
  it('keeps hostile finding, hint, thread and path text inert', async () => {
    mount()
    await loaded()
    // The finding whose body is hostile Markdown, opened in the pane
    fireEvent.click(within(findingsPanel()).getByRole('button', { name: /Unescaped/ }))
    await waitFor(() => expect(findingsPanel().querySelector('.finding-body')).not.toBeNull())
    const page = document.body
    expect(page.querySelector('script, iframe, b, picture')).toBeNull()
    expect(page.querySelector('img[src="x"], img[src^="https://evil"]')).toBeNull()
    expect(page.querySelector('a[href^="javascript"]')).toBeNull()
    expect(findingsPanel().textContent).toContain('<b>Unescaped</b> title stays text')
    expect(findingsPanel().textContent).toContain('[blocked link]')
    expect(page.textContent).not.toContain('‮')
    expect((window as unknown as { __diffXss?: boolean }).__diffXss).toBeUndefined()
    void HOSTILE_MARKDOWN
  })
})

describe('code references (REF-2): one click behaviour for every reference', () => {
  const HANDLER = 'polymon/handlers/ExperimentHandler.java'
  const QUERY_BUILDER = 'polymon/db/QueryBuilder.java'

  async function openFinding(title: RegExp) {
    await within(await screen.findByRole('tabpanel')).findByText('Potential SQL injection')
    fireEvent.click(within(findingsPanel()).getByRole('button', { name: title }))
  }

  const flashed = (path: string) =>
    [...(card(path)?.querySelectorAll<HTMLElement>('tr.flash') ?? [])].map((tr) =>
      [...tr.querySelectorAll('td.ln')].map((td) => td.textContent).join('|'),
    )

  it("a finding's flow step in a changed file is a link that lands on its lines in the diff", async () => {
    const { router } = mount('/prs/18287')
    await openFinding(/Incomplete validation/)
    const step = await within(findingsPanel()).findByRole('link', {
      name: `Flow step 1: ${HANDLER}:100`,
    })
    expect(step.getAttribute('href')).toMatch(/^\/prs\/18287\?ref=skeptic:a3b7947[0-9a-f]{33}:h:/)
    scrolled = []
    fireEvent.click(step)
    await waitFor(() => expect(flashed(HANDLER)).toEqual(['100|100']))
    expect(search(router).file).toBeUndefined()
    expect(screen.queryByTestId('code-editor')).toBeNull()
  })

  it('a flow step in a file the PR does not change opens it in the centre pane, at its line', async () => {
    const { router } = mount('/prs/18287')
    await openFinding(/Potential SQL injection/)
    fireEvent.click(
      await within(findingsPanel()).findByRole('link', {
        name: `Flow step 2: ${QUERY_BUILDER}:47`,
      }),
    )
    await waitFor(() => expect(search(router).file).toBe(QUERY_BUILDER))
    expect(search(router).line).toBe(47)
    const editor = await screen.findByTestId('code-editor')
    expect(editor.dataset.line).toBe('47')
    // And "Open in code screen" (Q2)
    const open = await screen.findByRole('link', { name: 'Open in code screen' })
    expect(open.closest('.ref-notice')).not.toBeNull()
    expect(open.getAttribute('href')).toMatch(
      /^\/code\/a3b7947[0-9a-f]{33}\/polymon\/db\/QueryBuilder\.java\?base=[0-9a-f]{40}#L47$/,
    )
  })

  it('a copied link to a flow step reopens the same place', async () => {
    mount('/prs/18287')
    await openFinding(/Incomplete validation/)
    const href = (
      await within(findingsPanel()).findByRole('link', { name: `Flow step 1: ${HANDLER}:100` })
    ).getAttribute('href')!
    cleanup()
    const { router } = mount(href)
    await waitFor(() => expect(flashed(HANDLER)).toEqual(['100|100']))
    expect(search(router).ref).toBe(new URL(href, 'http://x').searchParams.get('ref'))
  })

  it('a copied link to a step in an unchanged file reopens it in the centre pane', async () => {
    mount('/prs/18287')
    await openFinding(/Potential SQL injection/)
    const href = (
      await within(findingsPanel()).findByRole('link', {
        name: `Flow step 1: ${QUERY_BUILDER}:45`,
      })
    ).getAttribute('href')!
    cleanup()
    const { router } = mount(href)
    await waitFor(() => expect(search(router).file).toBe(QUERY_BUILDER))
    expect(search(router).line).toBe(45)
    // The jump the URL asked for replaced it: Back does not open it again
    expect(search(router).ref).toBeUndefined()
  })

  it('⌘-click opens the code screen in a new tab', async () => {
    const open = vi.spyOn(window, 'open').mockImplementation(() => null)
    mount('/prs/18287')
    await openFinding(/Incomplete validation/)
    fireEvent.click(
      await within(findingsPanel()).findByRole('link', { name: `Flow step 1: ${HANDLER}:100` }),
      { metaKey: true },
    )
    await waitFor(() =>
      expect(open).toHaveBeenCalledWith(
        expect.stringMatching(
          /^\/code\/a3b7947[0-9a-f]{33}\/polymon\/handlers\/ExperimentHandler\.java\?base=[0-9a-f]{40}#L100$/,
        ),
        '_blank',
        'noopener,noreferrer',
      ),
    )
  })

  it('an anchor in a changed file on lines no hunk shows opens the code screen (FIX-36)', async () => {
    const { router } = mount()
    await loaded()
    const outside = diffMockFindings[5]
    fireEvent.click(
      within(findingsPanel()).getByRole('button', { name: new RegExp(outside.title) }),
    )
    const link = await within(findingsPanel()).findByRole('link', {
      name: `Primary anchor: ${outside.anchors[0].path}:${outside.anchors[0].lines.start}`,
    })
    fireEvent.click(link)
    await waitFor(() => expect(router.state.location.pathname).toMatch(/^\/code\//))
    expect(router.state.location.pathname).toContain(outside.anchors[0].path)
    expect(router.state.location.hash).toBe(`L${outside.anchors[0].lines.start}`)
  })

  it('a hint and a thread are links that land on their zones', async () => {
    mount()
    await loaded()
    const hint = within(findingsPanel()).getByRole('link', { name: /^Hint, Risk/ })
    expect(hint.getAttribute('href')).toMatch(/\?ref=skeptic:/)
    fireEvent.click(hint)
    await waitFor(() =>
      expect(scrolled).toContain(card(pathOf(0))!.querySelector('[data-zone="hint:hint-1"]')),
    )
    const thread = within(findingsPanel()).getByRole('link', {
      name: /^GitHub thread by charlie/,
    })
    fireEvent.click(thread)
    await waitFor(() =>
      expect(scrolled).toContain(card(pathOf(1))!.querySelector('[data-zone="thread:thread-1"]')),
    )
  })

  it('a link to a ref made at an older head lands on its re-mapped lines and says it moved (Q3)', async () => {
    const { ANNOTATION_MOCK_ITEMS } = await import('../../mocks/annotations')
    const moved = ANNOTATION_MOCK_ITEMS.flatMap((a) => a.targets).find(
      (t) => t.resolved.state === 'MOVED' && t.ref.path && !t.ref.symbol,
    )!
    const at = moved.resolved.at!
    mount(`/prs/${DIFF_MOCK_PR}?ref=${moved.ref.text.replaceAll('%', '%25')}`)
    await loaded()
    const reason = await screen.findByText(/^Moved from :\d+ at c0ffee0/)
    const notice = reason.closest<HTMLElement>('.ref-notice')!
    expect(notice).toHaveAttribute('data-state', 'moved')
    expect(within(notice).getByText('moved')).toBeTruthy()
    await waitFor(() =>
      expect(flashed(at.path!)).toContainEqual(expect.stringContaining(`${at.lines!.start}`)),
    )
  })

  it('a link to a symbol opens its declaration, and a symbol the index lacks says why', async () => {
    const { FLOW } = await import('../../mocks/flow')
    const { DIFF_MOCK_HEAD } = await import('../../mocks/diff')
    const { buildCodeRef, formatCodeRef } = await import('../refs')
    const guard = formatCodeRef(
      buildCodeRef({ commit: DIFF_MOCK_HEAD, side: 'HEAD', symbol: FLOW.guard })!,
    )
    const { router } = mount(`/prs/${DIFF_MOCK_PR}?ref=${guard.replaceAll('%', '%25')}`)
    await waitFor(() =>
      expect(search(router).file).toBe('common/src/main/java/io/netspring/common/util/OrgIds.java'),
    )
    expect(search(router).line).toBe(20)

    cleanup()
    const gone = formatCodeRef(
      buildCodeRef({ commit: DIFF_MOCK_HEAD, side: 'HEAD', symbol: 'io.x.Gone#gone()' })!,
    )
    mount(`/prs/${DIFF_MOCK_PR}?ref=${gone.replaceAll('%', '%25')}`)
    await loaded()
    const reason = await screen.findByText(/The index has no declaration of this symbol/)
    expect(reason.closest('.ref-notice')).toHaveAttribute('data-state', 'unresolved')
  })
})

describe('annotations (REF-3)', () => {
  it('keeps the annotation filter in the URL, so a link reopens it', async () => {
    const { router } = mount()
    await loaded()
    const control = document.querySelector<HTMLElement>('.ann-filter')!
    fireEvent.click(
      within(control.querySelector<HTMLElement>('tr[data-kind="signal"]')!).getByRole('button', {
        name: 'Zone',
      }),
    )
    await waitFor(() => expect(search(router).ann).toBe('signal:zone'))
    await waitFor(() => expect(document.querySelector('[data-zone^="signal:"]')).not.toBeNull())
    fireEvent.click(within(control).getByRole('button', { name: 'Reset to defaults' }))
    await waitFor(() => expect(search(router).ann).toBeUndefined())

    cleanup()
    mount(`/prs/${DIFF_MOCK_PR}?ann=signal%3Azone%2C-GITHUB`)
    await loaded()
    await waitFor(() => expect(document.querySelector('[data-zone^="signal:"]')).not.toBeNull())
    expect(document.querySelector('[data-zone^="thread:"]')).toBeNull()
    expect(
      within(document.querySelector<HTMLElement>('tr[data-kind="signal"]')!).getByRole('button', {
        name: 'Zone',
      }),
    ).toHaveAttribute('aria-pressed', 'true')
  })

  it('badges the tree by kind and severity from the page, under the same filter', async () => {
    const { ANNOTATION_MOCK_ITEMS } = await import('../../mocks/annotations')
    const path = pathOf(0)
    const threads = ANNOTATION_MOCK_ITEMS.filter(
      (a) =>
        a.kind === 'github-thread' && a.targets.some((t) => (t.resolved.at ?? t.ref).path === path),
    ).length
    mount()
    await loaded()
    await waitFor(() => expect(treeItem(path)!.querySelector('.tree-badges')).not.toBeNull())
    const row = within(treeItem(path)!)
    expect(row.getByLabelText(/findings?$/)).toHaveClass('sk-tone-danger')
    if (threads > 0) {
      expect(
        row.getByRole('img', { name: `${threads} github thread${threads === 1 ? '' : 's'}` }),
      ).toBeTruthy()
    }
    cleanup()
    mount(`/prs/${DIFF_MOCK_PR}?ann=finding%3Aoff`)
    await loaded()
    await waitFor(() => expect(treeItem(path)!.querySelector('.tree-badges')).not.toBeNull())
    expect(treeItem(path)!.querySelector('.tree-findings')).toBeNull()
  })
})
