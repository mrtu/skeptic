import { fireEvent, screen, within } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import {
  ANNOTATION_MOCK_ITEMS,
  BIDI_TITLE,
  HOSTILE_ANNOTATION_MARK,
  HOSTILE_TITLE,
} from '../../mocks/annotations'
import { renderWithQueries } from '../diff/testing'
import { AnnotationRows, AnnotationZones, GutterMark, TreeBadges } from './components'
import { AnnotationActionsContext, type AnnotationActions } from './context'
import { zoneId } from './place'
import { kindSpec, registerKind, registeredKinds } from './registry'
import { annotation, linesTarget, symbolTarget } from './testing'
import type { Annotation, PlacedAnnotation } from './types'

const CONTRACT_KINDS = [
  'finding',
  'hint',
  'github-thread',
  'graph-note',
  'flow-step',
  'impacted-point',
  'story-node',
  'stage-note',
  'signal',
  'overlay-note',
  'overlay-flag',
  'proposal-evidence',
]

const placed = (
  a: Annotation,
  target = 0,
  surface: 'zone' | 'gutter' = 'zone',
): PlacedAnnotation => ({
  id: zoneId(a, target),
  annotation: a,
  target,
  surface,
})

function renderZones(items: PlacedAnnotation[], actions: Partial<AnnotationActions> = {}) {
  const value: AnnotationActions = {
    openFinding: vi.fn(),
    findings: new Map(),
    hints: new Map(),
    threads: new Map(),
    ...actions,
  }
  const result = renderWithQueries(
    <AnnotationActionsContext.Provider value={value}>
      <AnnotationZones items={items} />
    </AnnotationActionsContext.Provider>,
  )
  return { ...result, actions: value }
}

afterEach(() => {
  delete (window as unknown as Record<string, unknown>)[HOSTILE_ANNOTATION_MARK.split('.')[1]!]
})

describe('the registry', () => {
  it('registers every kind of the contract, in one order, with Q7’s defaults', () => {
    expect(
      registeredKinds()
        .map((s) => s.kind)
        .sort(),
    ).toEqual([...CONTRACT_KINDS].sort())
    for (const kind of CONTRACT_KINDS) {
      const spec = kindSpec(kind)
      expect(spec.known).toBe(true)
      expect(spec.surfaces).toContain(spec.defaultSurface)
    }
    // Signals and overlay notes: gutter by default, a zone through the filter
    expect(kindSpec('signal').defaultSurface).toBe('gutter')
    expect(kindSpec('signal').surfaces).toContain('zone')
    expect(kindSpec('overlay-note').defaultSurface).toBe('gutter')
    expect(kindSpec('overlay-note').surfaces).toContain('zone')
  })

  it('gives a kind nobody registered the generic renderers, its name as text', () => {
    const spec = kindSpec('quantum-<b>note</b>‮')
    expect(spec.known).toBe(false)
    expect(spec.defaultSurface).toBe('gutter')
    expect(spec.renderers.TreeBadge).toBeUndefined()
    expect(spec.label).toContain('⟨U+202E⟩')
  })

  it('registers a new kind, filling what it leaves out with the generic renderers', () => {
    const spec = registerKind({
      kind: 'test-kind',
      label: 'Test',
      plural: 'Tests',
      icon: 'bug',
      surfaces: ['off', 'gutter'],
      defaultSurface: 'gutter',
      order: 50,
    })
    expect(kindSpec('test-kind')).toBe(spec)
    expect(spec.renderers.Zone).toBe(kindSpec('nobody-knows').renderers.Zone)
  })
})

describe('the zone renderers', () => {
  it('draws every kind of the mock page, each by its own renderer, untrusted text as text', () => {
    const items = CONTRACT_KINDS.map((kind) => ANNOTATION_MOCK_ITEMS.find((a) => a.kind === kind)!)
    const { container } = renderZones(items.map((a) => placed(a)))
    expect(container.querySelectorAll('[data-zone]')).toHaveLength(CONTRACT_KINDS.length)
    for (const a of items) {
      const zone = container.querySelector(`[data-annotation="${CSS.escape(a.id)}"]`)
      expect(zone, a.kind).not.toBeNull()
    }
    expect(container.querySelector('img, script')).toBeNull()
  })

  it('renders hostile titles and excerpts as text, and shows bidi controls as markers', () => {
    const hostile = ANNOTATION_MOCK_ITEMS.filter(
      (a) => a.title === HOSTILE_TITLE || a.title === BIDI_TITLE || a.excerpt?.includes('<script>'),
    )
    expect(hostile.length).toBeGreaterThan(5)
    const { container } = renderZones(hostile.map((a) => placed(a)))
    expect(container.querySelector('img, script')).toBeNull()
    expect(container.textContent).toContain('<img src=x onerror=')
    expect(container.textContent).toContain('⟨U+202E⟩')
    expect(container.textContent).not.toContain('‮')
    expect((window as unknown as Record<string, unknown>).__annotationXss).toBeUndefined()
  })

  it('shows a finding’s full body from /findings when it has it, and opens the finding from the zone', () => {
    const a = annotation({
      kind: 'finding',
      id: 'K1',
      severity: 'BLOCKER',
      title: 'From the page',
      excerpt: 'The excerpt',
      targets: [linesTarget('a.java', 'HEAD', 3)],
    })
    const finding = {
      key: 'K1',
      pr: 1,
      severity: 'BLOCKER' as const,
      title: 'From findings',
      body: 'The **whole** body',
      introduced: 'INTRODUCED' as const,
      origin: 'FILE' as const,
      status: 'OPEN' as const,
      anchors: [],
      flow: [],
      pendingEdits: [],
    }
    const { container, actions } = renderZones([placed(a)], {
      findings: new Map([['K1', finding]]),
    })
    const zone = container.querySelector('[data-zone="finding:K1:0"]')!
    expect(zone).toHaveClass('diff-zone-finding', 'diff-zone-blocker')
    expect(zone.querySelector('strong')!.textContent).toBe('whole')
    fireEvent.click(within(zone as HTMLElement).getByRole('button', { name: 'From findings' }))
    expect(actions.openFinding).toHaveBeenCalledWith('K1', 'diff')
  })

  it('labels a moved target, a lost one and one written before the last push (Q3)', () => {
    const moved = annotation({
      kind: 'finding',
      id: 'M',
      targets: [
        linesTarget('a.java', 'HEAD', 2, 3, {
          resolved: { state: 'MOVED', reason: 'Moved from :2 at c0ffee0' },
        }),
      ],
      outOfDate: 'HEAD_CHANGED',
    })
    const lost = annotation({
      kind: 'github-thread',
      id: 'L',
      targets: [
        linesTarget('a.java', 'HEAD', 2, 3, {
          resolved: { state: 'LOST', at: undefined, inDiff: false, reason: 'Gone' },
        }),
      ],
    })
    renderZones([placed(moved), placed(lost)])
    expect(screen.getByText('moved')).toBeInTheDocument()
    expect(screen.getByText('lost')).toBeInTheDocument()
    expect(screen.getByText(`written at ${'b'.repeat(7)}`)).toBeInTheDocument()
    expect(document.querySelector('[data-zone="thread:L"]')).toHaveClass('ann-lost')
    expect(document.querySelector('[data-zone="finding:M:0"]')).toHaveClass('ann-dimmed')
  })

  it('shows a symbol the annotation is about as a code link, and opens a flow step’s finding', () => {
    const note = annotation({
      kind: 'graph-note',
      id: 'g',
      title: 'Only when the cache misses',
      targets: [symbolTarget('io.x.Service#save(io.x.E)', { path: 'a.java', start: 3, end: 9 })],
    })
    const step = {
      ...annotation({ kind: 'flow-step', id: 'K9:1', targets: [linesTarget('a.java', 'HEAD', 4)] }),
      owner: { kind: 'finding', id: 'K9' },
    }
    const { actions } = renderZones([placed(note), placed(step)])
    expect(screen.getByText('Graph note · Condition')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: /Service.save/ })).toBeInTheDocument()
    fireEvent.click(screen.getByRole('button', { name: 'Open finding' }))
    expect(actions.openFinding).toHaveBeenCalledWith('K9', 'diff')
  })

  it('draws an unknown kind with the generic zone', () => {
    const odd = annotation({
      kind: 'from-the-future',
      id: 'x',
      title: 'A <b>new</b> kind',
      targets: [linesTarget('a.java', 'HEAD', 1)],
    })
    const { container } = renderZones([placed(odd)])
    expect(container.querySelector('.ann-zone')).not.toBeNull()
    expect(screen.getByText('A <b>new</b> kind')).toBeInTheDocument()
    expect(container.querySelector('b')).toBeNull()
  })
})

describe('gutter marks, rows and tree badges', () => {
  const f = annotation({
    kind: 'finding',
    id: 'F',
    tone: 'danger',
    targets: [linesTarget('a', 'HEAD', 1)],
  })
  const s = annotation({
    kind: 'signal',
    id: 'S',
    tone: 'neutral',
    targets: [linesTarget('a', 'HEAD', 1)],
  })

  it('marks a line in its strongest tone with the first kind’s icon, named by what it holds', () => {
    const onToggle = vi.fn()
    renderWithQueries(
      <GutterMark items={[placed(s, 0, 'gutter'), placed(f)]} open={false} onToggle={onToggle} />,
    )
    const mark = screen.getByRole('button', { name: '2 annotations: Finding, Signal' })
    expect(mark).toHaveClass('sk-tone-danger')
    expect(mark).toHaveAttribute('aria-expanded', 'false')
    expect(mark.querySelector('.ann-mark-count')).toHaveAttribute('data-count', '2')
    // The count is drawn by CSS, so a copied selection never carries it
    expect(mark.textContent).toBe('')
    fireEvent.click(mark)
    expect(onToggle).toHaveBeenCalled()
  })

  it('lists annotations as rows with a code link each', () => {
    renderWithQueries(<AnnotationRows items={[placed(f), placed(s, 0, 'gutter')]} label="Rows" />)
    const rows = within(screen.getByRole('list', { name: 'Rows' })).getAllByRole('listitem')
    expect(rows).toHaveLength(2)
    expect(within(rows[1]!).getByText('Signal · catch-all')).toBeInTheDocument()
    expect(within(rows[1]!).getByRole('link', { name: /a:1/ })).toBeInTheDocument()
  })

  it('draws tree badges by kind, nothing for a kind with none', () => {
    renderWithQueries(
      <TreeBadges
        counts={[
          { kind: 'finding', count: 3, worst: 'WARNING', tone: 'attention' },
          { kind: 'impacted-point', count: 1, tone: 'attention' },
          { kind: 'signal', count: 9, tone: 'neutral' },
        ]}
      />,
    )
    expect(screen.getByLabelText('3 findings')).toHaveClass('tree-findings', 'sk-tone-attention')
    expect(screen.getByRole('img', { name: '1 impacted point' })).toHaveClass('tree-ann-dot')
    expect(screen.queryByLabelText(/signal/)).toBeNull()
  })
})
