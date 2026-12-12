import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { act, createEvent, fireEvent, render, screen, waitFor } from '@testing-library/react'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { diffKeys } from '../api'
import { clearHighlightCache } from '../highlight/highlightFile'
import { readSource } from '../highlight/source'
import type { HighlightSource } from '../highlight/types'
import type { DiffLine, FileDiff, Hunk } from '../types'
import { annotation, linesTarget } from '../../annotations/testing'
import { placeZones } from '../model/zones'
import { FakeIntersectionObserver } from '../testing'
import { LARGE_DIFF_LINES, LightDiff } from './LightDiff'

// UX-14: syntax colours. The file reads are stubbed: each test says what the commits hold
vi.mock('../highlight/source', async (actual) => ({
  ...(await actual<typeof import('../highlight/source')>()),
  readSource: vi.fn(),
}))
const read = vi.mocked(readSource)

function hunkWithLongContext(): Hunk {
  const lines: DiffLine[] = []
  for (let n = 1; n <= 12; n++)
    lines.push({ kind: 'CONTEXT', baseLine: n, headLine: n, text: `line ${n}` })
  lines.push({ kind: 'REMOVED', baseLine: 13, text: 'old 13' })
  lines.push({ kind: 'ADDED', headLine: 13, text: 'new 13' })
  return { baseStart: 1, baseCount: 13, headStart: 1, headCount: 13, section: 'run()', lines }
}

const noZones = placeZones([], [])

describe('LightDiff', () => {
  it('collapses unchanged lines until asked to show them', () => {
    render(<LightDiff hunks={[hunkWithLongContext()]} zones={noZones} mode="unified" />)
    expect(screen.getByText('@@ -1,13 +1,13 @@ run()')).toBeInTheDocument()
    expect(screen.queryByText('line 1')).toBeNull()
    expect(screen.getByText('line 10')).toBeInTheDocument()

    fireEvent.click(screen.getByRole('button', { name: 'Show 9 unchanged lines' }))

    expect(screen.getByText('line 1')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /unchanged/ })).toBeNull()
  })

  it('shows markers and line numbers per side in unified view', () => {
    render(<LightDiff hunks={[hunkWithLongContext()]} zones={noZones} mode="unified" />)
    const removed = screen.getByText('old 13').closest('tr')!
    expect([...removed.querySelectorAll('td')].map((td) => td.textContent)).toEqual([
      '13',
      '',
      '',
      '-',
      'old 13',
    ])
    const added = screen.getByText('new 13').closest('tr')!
    expect([...added.querySelectorAll('td')].map((td) => td.textContent)).toEqual([
      '',
      '13',
      '',
      '+',
      'new 13',
    ])
  })

  it('puts the removed and added line side by side in split view', () => {
    render(<LightDiff hunks={[hunkWithLongContext()]} zones={noZones} mode="split" />)
    const row = screen.getByText('old 13').closest('tr')!
    expect([...row.querySelectorAll('td')].map((td) => td.textContent)).toEqual([
      '13',
      '',
      '-',
      'old 13',
      '13',
      '',
      '+',
      'new 13',
    ])
    expect(screen.getByRole('button', { name: 'Show 9 unchanged lines' })).toBeInTheDocument()
  })

  it('says how many lines are hidden before a hunk', () => {
    const hunk: Hunk = {
      baseStart: 41,
      baseCount: 1,
      headStart: 41,
      headCount: 1,
      lines: [{ kind: 'CONTEXT', baseLine: 41, headLine: 41, text: 'x' }],
    }
    render(<LightDiff hunks={[hunk]} zones={noZones} mode="unified" />)
    expect(screen.getByText('40 unchanged lines')).toBeInTheDocument()
  })
})

function hunkWithChanges(count: number): Hunk {
  const lines: DiffLine[] = []
  for (let n = 1; n <= count; n++) lines.push({ kind: 'ADDED', headLine: n, text: `added ${n}` })
  return { baseStart: 0, baseCount: 0, headStart: 1, headCount: count, lines }
}

describe('LightDiff over the line limit', () => {
  it('renders nothing past 3,000 changed lines by default', () => {
    expect(LARGE_DIFF_LINES).toBe(3000)
    const { container } = render(
      <LightDiff hunks={[hunkWithChanges(3001)]} zones={noZones} mode="unified" />,
    )
    expect(screen.getByText('Large diff not rendered')).toBeInTheDocument()
    expect(container.querySelectorAll('tr.light-diff-line')).toHaveLength(0)
  })

  it('renders a diff at the limit', () => {
    render(<LightDiff hunks={[hunkWithChanges(5)]} zones={noZones} mode="unified" lineLimit={5} />)
    expect(screen.queryByText('Large diff not rendered')).toBeNull()
    expect(screen.getByText('added 5')).toBeInTheDocument()
  })

  it('renders a large diff once asked to, in either layout', () => {
    const { container } = render(
      <LightDiff hunks={[hunkWithChanges(6)]} zones={noZones} mode="split" lineLimit={5} />,
    )
    expect(screen.queryByText('added 1')).toBeNull()
    expect(screen.getByText(/6 changed lines/)).toBeInTheDocument()

    fireEvent.click(screen.getByRole('button', { name: 'Load diff' }))

    expect(screen.queryByText('Large diff not rendered')).toBeNull()
    expect(container.querySelectorAll('tr.light-diff-line')).toHaveLength(6)
  })
})

const HEAD_FILE = [
  'class A {',
  '  /* note',
  '  int x = 1;',
  '  */',
  '  String s = "new";',
  '}',
].join('\n')
const BASE_FILE = HEAD_FILE.replace('"new"', '"old"')

/** Lines 3-5 of A.java: line 3 is inside a block comment that opens before the hunk. */
function javaHunk(): Hunk {
  return {
    baseStart: 3,
    baseCount: 3,
    headStart: 3,
    headCount: 3,
    lines: [
      { kind: 'CONTEXT', baseLine: 3, headLine: 3, text: '  int x = 1;' },
      { kind: 'CONTEXT', baseLine: 4, headLine: 4, text: '  */' },
      { kind: 'REMOVED', baseLine: 5, text: '  String s = "old";' },
      { kind: 'ADDED', headLine: 5, text: '  String s = "new";' },
    ],
  }
}

const SOURCE: HighlightSource = { path: 'A.java', change: 'MODIFIED', head: 'h1', mergeBase: 'b1' }

function files() {
  read.mockImplementation(async (sha) => ({
    kind: 'text',
    text: sha === 'h1' ? HEAD_FILE : BASE_FILE,
  }))
}

const table = (container: HTMLElement) => container.querySelector('table.light-diff')!
const status = (container: HTMLElement) => table(container).getAttribute('data-highlight')
const codeOf = (container: HTMLElement, text: string) =>
  [...container.querySelectorAll('td.code')].find((td) => td.textContent === text)!

/** happy-dom lays nothing out: a table here has the height a browser would give it, or none. */
function layOut(height: number) {
  Object.defineProperty(HTMLTableElement.prototype, 'offsetHeight', {
    configurable: true,
    get: () => height,
  })
}

describe('LightDiff colours', () => {
  beforeEach(() => {
    clearHighlightCache()
    read.mockReset()
    // In view and laid out, unless a test says otherwise
    vi.stubGlobal('IntersectionObserver', FakeIntersectionObserver)
    FakeIntersectionObserver.revealOnObserve = true
    layOut(100)
  })
  afterEach(() => {
    vi.unstubAllGlobals()
    FakeIntersectionObserver.reset()
    delete (HTMLTableElement.prototype as { offsetHeight?: number }).offsetHeight
  })

  it('does not parse a table with no box', async () => {
    layOut(0)
    files()
    const { container } = render(
      <LightDiff hunks={[javaHunk()]} zones={noZones} mode="unified" source={SOURCE} />,
    )
    await new Promise((resolve) => setTimeout(resolve, 30))
    expect(read).not.toHaveBeenCalled()
    expect(status(container)).toBe('pending')
    expect(container.querySelectorAll('td.code span')).toHaveLength(0)
  })

  it.each(['unified', 'split'] as const)(
    'shows the lines plain first, then coloured from the whole file, in %s view',
    async (mode) => {
      files()
      const { container } = render(
        <LightDiff hunks={[javaHunk()]} zones={noZones} mode={mode} source={SOURCE} />,
      )
      // First paint: every line is there, plain
      expect(status(container)).toBe('pending')
      expect(container.querySelectorAll('td.code span')).toHaveLength(0)
      expect(codeOf(container, '  String s = "new";')).toBeDefined()

      await waitFor(() => expect(status(container)).toBe('done'))
      // Line 3 is in a comment that opens on line 2, outside the hunk
      expect(codeOf(container, '  int x = 1;').innerHTML).toBe(
        '<span class="tok-comment">  int x = 1;</span>',
      )
      // The added line from the head, the removed one from the base
      expect(codeOf(container, '  String s = "new";').innerHTML).toBe(
        '  <span class="tok-type">String</span> s = <span class="tok-string">"new"</span>;',
      )
      expect(
        codeOf(container, '  String s = "old";').querySelector('.tok-string')!.textContent,
      ).toBe('"old"')
      expect(read).toHaveBeenCalledWith('h1', 'A.java')
      expect(read).toHaveBeenCalledWith('b1', 'A.java')
    },
  )

  it('colours from the hunks alone when the file cannot be read', async () => {
    read.mockResolvedValue(undefined)
    const { container } = render(
      <LightDiff hunks={[javaHunk()]} zones={noZones} mode="unified" source={SOURCE} />,
    )
    await waitFor(() => expect(status(container)).toBe('done'))
    // Without the lines before the hunk, line 3 is code
    expect(codeOf(container, '  int x = 1;').querySelector('.tok-keyword')!.textContent).toBe('int')
  })

  it('keeps a zone under its line in a coloured hunk', async () => {
    files()
    const zones = placeZones(
      [javaHunk()],
      [
        {
          side: 'HEAD',
          start: 5,
          end: 5,
          item: {
            id: 'thread:t1',
            target: 0,
            surface: 'zone',
            annotation: annotation({
              kind: 'github-thread',
              id: 't1',
              title: 'A comment in a coloured hunk',
              targets: [linesTarget('A.java', 'HEAD', 5)],
            }),
          },
        },
      ],
    )
    const { container } = render(
      <LightDiff hunks={[javaHunk()]} zones={zones} mode="unified" source={SOURCE} />,
    )
    await waitFor(() => expect(status(container)).toBe('done'))
    const rows = [...container.querySelectorAll('tbody tr')]
    const zoneAt = rows.findIndex((tr) => tr.classList.contains('light-diff-zone'))
    expect(rows[zoneAt].textContent).toContain('A comment in a coloured hunk')
    expect(rows[zoneAt - 1].querySelector('.tok-string')!.textContent).toBe('"new"')
  })

  it('leaves a language it does not colour plain, and reads nothing', async () => {
    files()
    const { container } = render(
      <LightDiff
        hunks={[javaHunk()]}
        zones={noZones}
        mode="unified"
        source={{ ...SOURCE, path: 'A.kt' }}
      />,
    )
    await new Promise((resolve) => setTimeout(resolve, 30))
    expect(status(container)).toBe('off')
    expect(container.querySelectorAll('td.code span')).toHaveLength(0)
    expect(read).not.toHaveBeenCalled()
  })

  it('leaves a large file plain and says so', async () => {
    read.mockResolvedValue({ kind: 'large' })
    const { container } = render(
      <LightDiff hunks={[javaHunk()]} zones={noZones} mode="unified" source={SOURCE} />,
    )
    await waitFor(() => expect(status(container)).toBe('large'))
    expect(screen.getByText('Not coloured: too large')).toBeInTheDocument()
    expect(container.querySelectorAll('td.code span')).toHaveLength(0)
  })

  it('tells the caller how far the colours are instead, when asked', async () => {
    read.mockResolvedValue({ kind: 'large' })
    const statuses: string[] = []
    render(
      <LightDiff
        hunks={[javaHunk()]}
        zones={noZones}
        mode="unified"
        source={SOURCE}
        onHighlightStatus={(s) => statuses.push(s)}
      />,
    )
    await waitFor(() => expect(statuses.at(-1)).toBe('large'))
    expect(statuses[0]).toBe('pending')
    expect(screen.queryByText('Not coloured: too large')).toBeNull()
  })

  it('keeps hostile text as text in the coloured spans', async () => {
    const hostile = 'const s = "<script>window.__x=1</script>" ‮<img src=x onerror=alert(1)> ⁦x⁩'
    read.mockResolvedValue(undefined)
    const hunk: Hunk = {
      baseStart: 0,
      baseCount: 0,
      headStart: 1,
      headCount: 1,
      lines: [{ kind: 'ADDED', headLine: 1, text: hostile }],
    }
    const { container } = render(
      <LightDiff
        hunks={[hunk]}
        zones={noZones}
        mode="unified"
        source={{ path: 'x.tsx', change: 'ADDED', head: 'h1' }}
      />,
    )
    await waitFor(() => expect(status(container)).toBe('done'))
    const code = container.querySelector('td.code')!
    expect(code.querySelectorAll('span').length).toBeGreaterThan(0)
    expect(code.querySelector('script, img')).toBeNull()
    expect(code.textContent).toBe(hostile)
    expect(code.querySelector('.tok-string')!.textContent).toBe('"<script>window.__x=1</script>"')
  })

  it('copies plain text only', async () => {
    files()
    const { container } = render(
      <LightDiff hunks={[javaHunk()]} zones={noZones} mode="unified" source={SOURCE} />,
    )
    await waitFor(() => expect(status(container)).toBe('done'))
    const cell = codeOf(container, '  String s = "new";')
    const range = document.createRange()
    range.selectNodeContents(cell)
    const selection = window.getSelection()!
    selection.removeAllRanges()
    selection.addRange(range)
    const data = new Map<string, string>()
    const clipboardData = { setData: (type: string, value: string) => data.set(type, value) }
    const event = createEvent.copy(cell, { clipboardData })
    fireEvent(cell, event)
    expect(event.defaultPrevented).toBe(true)
    expect([...data]).toEqual([['text/plain', '  String s = "new";']])
  })

  it('finds the file in the query cache when not given it', async () => {
    files()
    const hunks = [javaHunk()]
    const client = new QueryClient()
    const diff: FileDiff = {
      path: 'A.java',
      change: 'MODIFIED',
      binary: false,
      mergeBase: 'b1',
      hunks,
    }
    client.setQueryData(diffKeys.diff(7, 'h1', 'A.java'), diff)
    const { container } = render(
      <QueryClientProvider client={client}>
        <LightDiff hunks={hunks} zones={noZones} mode="unified" />
      </QueryClientProvider>,
    )
    await waitFor(() => expect(status(container)).toBe('done'))
    // The head is the one the query asked for, as the diff does not carry it
    expect(read).toHaveBeenCalledWith('h1', 'A.java')
    expect(read).toHaveBeenCalledWith('b1', 'A.java')
  })

  it('colours a file only once it comes near the viewport', async () => {
    FakeIntersectionObserver.revealOnObserve = false
    files()
    const { container } = render(
      <LightDiff hunks={[javaHunk()]} zones={noZones} mode="unified" source={SOURCE} />,
    )
    await new Promise((resolve) => setTimeout(resolve, 30))
    expect(read).not.toHaveBeenCalled()
    expect(status(container)).toBe('pending')

    act(() => FakeIntersectionObserver.reveal())

    await waitFor(() => expect(status(container)).toBe('done'))
    expect(read).toHaveBeenCalled()
  })
})
