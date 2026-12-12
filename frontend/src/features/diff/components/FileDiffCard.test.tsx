// A file card fed by the annotation page (REF-3): zones and gutter marks under their lines, lost targets above the
// file (Q3), whole-file marks, and UX-14's "too large" note in the header. The diff is seeded in the query cache, so
// no request leaves the test
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { fireEvent, render, screen, waitFor, within } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { annotationsByPath, DEFAULT_FILTER, parseFilter, type Annotation } from '../../annotations'
import { annotation, linesTarget } from '../../annotations/testing'
import { diffKeys } from '../api'
import { clearHighlightCache } from '../highlight/highlightFile'
import { readSource } from '../highlight/source'
import { FakeIntersectionObserver } from '../testing'
import type { ChangedFile, DiffMode, FileDiff } from '../types'
import { FileDiffCard } from './FileDiffCard'

vi.mock('../highlight/source', async (actual) => ({
  ...(await actual<typeof import('../highlight/source')>()),
  readSource: vi.fn(),
}))
const read = vi.mocked(readSource)

const PR = 7
const HEAD = 'a'.repeat(40)
const PATH = 'src/A.java'

const FILE: ChangedFile = {
  path: PATH,
  change: 'MODIFIED',
  additions: 2,
  deletions: 1,
  binary: false,
  viewed: false,
}

const DIFF: FileDiff = {
  path: PATH,
  change: 'MODIFIED',
  head: HEAD,
  mergeBase: 'b'.repeat(40),
  binary: false,
  tooLarge: false,
  hunks: [
    {
      baseStart: 1,
      baseCount: 3,
      headStart: 1,
      headCount: 4,
      lines: [
        { kind: 'CONTEXT', baseLine: 1, headLine: 1, text: 'class A {' },
        { kind: 'REMOVED', baseLine: 2, text: 'int old;' },
        { kind: 'ADDED', headLine: 2, text: 'int a;' },
        { kind: 'ADDED', headLine: 3, text: 'int b;' },
        { kind: 'CONTEXT', baseLine: 3, headLine: 4, text: '}' },
      ],
    },
  ],
}

beforeEach(() => {
  clearHighlightCache()
  read.mockResolvedValue({ kind: 'text', text: 'class A {\nint a;\nint b;\n}' })
  vi.stubGlobal('IntersectionObserver', FakeIntersectionObserver)
  FakeIntersectionObserver.revealOnObserve = true
  Object.defineProperty(HTMLTableElement.prototype, 'offsetHeight', {
    configurable: true,
    get: () => 100,
  })
})
afterEach(() => {
  vi.unstubAllGlobals()
  FakeIntersectionObserver.reset()
  delete (HTMLTableElement.prototype as { offsetHeight?: number }).offsetHeight
})

function renderCard(
  items: Annotation[],
  { filter = DEFAULT_FILTER, mode = 'unified' as DiffMode, diff = DIFF } = {},
) {
  const client = new QueryClient({
    defaultOptions: { queries: { retry: false, staleTime: Infinity } },
  })
  client.setQueryData(diffKeys.diff(PR, HEAD, PATH), diff)
  const file = annotationsByPath(items, filter).get(PATH) ?? { lines: [], lost: [], file: [] }
  return render(
    <QueryClientProvider client={client}>
      <FileDiffCard
        pr={PR}
        head={HEAD}
        file={FILE}
        annotations={file}
        mode={mode}
        focused={false}
        onFocus={() => {}}
        onViewed={() => {}}
      />
    </QueryClientProvider>,
  )
}

const finding = (id: string, line: number) =>
  annotation({
    kind: 'finding',
    id,
    severity: 'WARNING',
    title: `Finding ${id}`,
    targets: [linesTarget(PATH, 'HEAD', line)],
  })
const signal = (id: string, line: number) =>
  annotation({
    kind: 'signal',
    id,
    title: `Signal ${id}`,
    targets: [linesTarget(PATH, 'HEAD', line)],
  })

function lineRow(text: string): HTMLTableRowElement {
  const cell = [...document.querySelectorAll('td.code')].find((td) => td.textContent === text)
  if (!cell) throw new Error(`no line ${text}`)
  return cell.closest('tr')!
}

describe('gutter marks', () => {
  it('marks a line with what the filter shows there, a zone only for zone kinds (Q7)', async () => {
    renderCard([finding('F', 3), signal('S', 2)])
    await waitFor(() => lineRow('int b;'))
    const marked = lineRow('int a;')
    expect(within(marked).getByRole('button', { name: '1 annotation: Signal' })).toBeInTheDocument()
    // No zone for the signal, a zone and a mark for the finding
    expect(marked.nextElementSibling?.classList.contains('light-diff-zone')).toBe(false)
    const withZone = lineRow('int b;')
    expect(
      within(withZone).getByRole('button', { name: '1 annotation: Finding' }),
    ).toBeInTheDocument()
    expect(withZone.nextElementSibling).toHaveClass('light-diff-zone')
  })

  it('opens a line’s annotations as rows under it, and closes them again', async () => {
    renderCard([signal('S', 2), signal('T', 2)])
    await waitFor(() => lineRow('int a;'))
    const mark = within(lineRow('int a;')).getByRole('button', { name: '2 annotations: Signal' })
    fireEvent.click(mark)
    expect(mark).toHaveAttribute('aria-expanded', 'true')
    const rows = screen.getByRole('list', { name: '2 annotations: Signal' })
    expect(
      within(rows)
        .getAllByRole('listitem')
        .map((li) => li.textContent),
    ).toEqual([expect.stringContaining('Signal S'), expect.stringContaining('Signal T')])
    expect(lineRow('int a;').nextElementSibling).toHaveClass('light-diff-peek')
    fireEvent.click(mark)
    expect(screen.queryByRole('list', { name: '2 annotations: Signal' })).toBeNull()
  })

  it('shows signals as zones through the filter', async () => {
    renderCard([signal('S', 2)], { filter: parseFilter('signal:zone') })
    await waitFor(() => lineRow('int a;'))
    const next = lineRow('int a;').nextElementSibling!
    expect(next).toHaveClass('light-diff-zone')
    expect(within(next as HTMLElement).getByText('Signal S')).toBeInTheDocument()
  })

  it('puts base marks on the left and head marks on the right in split view', async () => {
    const base = annotation({ kind: 'hint', id: 'b', targets: [linesTarget(PATH, 'BASE', 2)] })
    const { container } = renderCard([base, signal('S', 2)], { mode: 'split' })
    await waitFor(() => lineRow('int a;'))
    const row = lineRow('int a;')
    const marks = [...row.querySelectorAll('td.mark')]
    expect(marks).toHaveLength(2)
    expect(
      within(marks[0] as HTMLElement).getByRole('button', { name: '1 annotation: Hint' }),
    ).toBeTruthy()
    expect(
      within(marks[1] as HTMLElement).getByRole('button', { name: '1 annotation: Signal' }),
    ).toBeTruthy()
    expect(container.querySelectorAll('col.col-mark')).toHaveLength(2)
  })

  it('keeps a marked context line out of a folded run', async () => {
    const lines = Array.from({ length: 14 }, (_, i) => ({
      kind: 'CONTEXT' as const,
      baseLine: i + 1,
      headLine: i + 1,
      text: `ctx ${i + 1}`,
    }))
    const long: FileDiff = {
      ...DIFF,
      hunks: [
        {
          baseStart: 1,
          baseCount: 14,
          headStart: 1,
          headCount: 15,
          lines: [...lines, { kind: 'ADDED', headLine: 15, text: 'added' }],
        },
      ],
    }
    renderCard([signal('S', 4)], { diff: long })
    await waitFor(() => lineRow('added'))
    expect(within(lineRow('ctx 4')).getByRole('button', { name: /Signal/ })).toBeTruthy()
    // The run after it is still folded
    expect([...document.querySelectorAll('td.code')].some((td) => td.textContent === 'ctx 9')).toBe(
      false,
    )
  })
})

describe('stale targets (Q3)', () => {
  it('puts a moved finding at its new lines with a moved label, and a lost one above the file', async () => {
    const moved = annotation({
      kind: 'finding',
      id: 'M',
      title: 'Moved one',
      targets: [
        linesTarget(PATH, 'HEAD', 40, 41, {
          commit: 'c'.repeat(40),
          resolved: {
            state: 'MOVED',
            at: linesTarget(PATH, 'HEAD', 2, 3).ref,
            reason: 'Moved from :40 at ccccccc',
          },
        }),
      ],
      outOfDate: 'HEAD_CHANGED',
    })
    const lost = annotation({
      kind: 'finding',
      id: 'L',
      title: 'Lost one',
      targets: [
        linesTarget(PATH, 'HEAD', 90, 90, {
          resolved: { state: 'LOST', at: undefined, inDiff: false, reason: 'The lines are gone' },
        }),
      ],
    })
    renderCard([moved, lost])
    await waitFor(() => lineRow('int b;'))
    const zone = lineRow('int b;').nextElementSibling as HTMLElement
    expect(within(zone).getByRole('button', { name: 'Moved one' })).toBeTruthy()
    expect(within(zone).getByText('moved')).toBeInTheDocument()
    expect(within(zone).getByText(`written at ${'b'.repeat(7)}`)).toBeInTheDocument()

    const lostList = document.querySelector<HTMLElement>('.ann-lost-list')!
    expect(lostList).toHaveTextContent('Lost at this head')
    expect(within(lostList).getByRole('button', { name: 'Lost one' })).toBeTruthy()
    expect(within(lostList).getByText('lost')).toBeInTheDocument()
    // The lost list sits above the table
    expect(lostList.compareDocumentPosition(document.querySelector('table')!)).toBe(
      Node.DOCUMENT_POSITION_FOLLOWING,
    )
  })

  it('opens the marks of the whole file above its hunks', async () => {
    const wide = annotation({
      kind: 'signal',
      id: 'W',
      title: 'On the file',
      targets: [
        {
          ...linesTarget(PATH, 'HEAD', 1),
          resolved: {
            state: 'CURRENT',
            inDiff: true,
            at: { ...linesTarget(PATH, 'HEAD', 1).ref, lines: undefined },
          },
        },
      ],
    })
    renderCard([wide])
    const mark = await screen.findByRole('button', { name: '1 annotation: Signal' })
    expect(mark.closest('.ann-file-marks')).not.toBeNull()
    fireEvent.click(mark)
    expect(screen.getByText('On the file')).toBeInTheDocument()
  })
})

describe('the header', () => {
  it('says a file too large to colour in its header, not above the table (UX-14)', async () => {
    read.mockResolvedValue({ kind: 'large' })
    // A diff of its own: the colours are cached by the hunks
    const { container } = renderCard([], { diff: structuredClone(DIFF) })
    await waitFor(() =>
      expect(container.querySelector('table')).toHaveAttribute('data-highlight', 'large'),
    )
    const note = await screen.findByText('Not coloured: too large')
    expect(note.closest('header')).not.toBeNull()
    expect(container.querySelector('.file-diff-body .light-diff-plain-note')).toBeNull()
  })
})
