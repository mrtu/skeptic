import { useQuery, useQueryClient } from '@tanstack/react-query'
import { useCallback, useEffect, useMemo, useRef } from 'react'
import { apiClient } from '../../api/client'
import {
  CountChips,
  EmptyState,
  SkepticMark,
  useShortcut,
  VerdictBadge,
  type SeverityCounts,
} from '../../ui'
import { useAnnotationPage } from '../annotations/api'
import { AnnotationActionsContext, type AnnotationActions } from '../annotations/context'
import { kindSpec } from '../annotations/registry'
import { diffKeys, usePrFindings, usePrHints } from '../diff/api'
import type { ElkLike } from '../flow/layout'
import type { NodeFinding } from '../flow/model'
import { usePlan, usePr } from '../plan/api'
import { planIsBehind, type Story } from '../plan/model'
import { buildCodeRef, type CodeRef } from '../refs/codeRef'
import { linesInHunks } from '../refs/resolve'
import { CodeRefResolverContext, useCodeRefResolver } from '../refs/resolver'
import { openCounts } from '../review/counts'
import { SafeMarkdown } from '../review/markdown'
import type { WorkspaceSearch } from '../workspace/search'
import { fetchFileDiff, refreshAnnotations, useExplanation } from './api'
import { ExplainMap } from './ExplainMap'
import { ExplainStories } from './ExplainStories'
import { ExplainTree } from './ExplainTree'
import { ExplanationPanel } from './ExplanationPanel'
import {
  breadcrumb,
  enclosingNode,
  isRunning,
  mapId,
  nodeAt,
  nodeLocations,
  outOfDateReasons,
  placeAnnotations,
  placeStageNotes,
  reviewSummary,
  stepFrom,
  stepOrder,
  storyCounts,
  storyMap,
  type Cursor,
  type Placement,
} from './model'
import { locatedRef, useExplainResolver } from './resolver'
import { StepView } from './StepView'
import { useDiffCursor } from './useDiffCursor'
import './explain.css'

const SCOPE = 'Explain'

export interface ExplainViewProps {
  pr: number
  search: WorkspaceSearch
  onSearch: (next: WorkspaceSearch, options?: { replace?: boolean }) => void
  /** ELK for the map, for tests: the app lays out in a worker. */
  elk?: ElkLike
}

/** The end of the tour (§3, step 6): the review's verdict and summary, so the tour ends with the conclusion. */
function Finish({ pr }: { pr: number }) {
  const prQuery = usePr(pr)
  const findings = usePrFindings(pr)
  const { data: reviewFile } = useQuery({
    queryKey: ['reviewFile', pr],
    queryFn: async () => {
      const { data } = await apiClient.GET('/api/prs/{n}/review-file', {
        params: { path: { n: pr } },
      })
      return data ?? null
    },
  })
  const verdict = prQuery.data?.review?.verdict
  const summary = reviewSummary(reviewFile?.raw)
  const counts = (prQuery.data?.findingCounts ?? openCounts(findings.data ?? [])) as SeverityCounts
  return (
    <section className="explain-finish" aria-label="The review's conclusion">
      <div className="explain-pane-head">
        <h4 className="explain-pane-title">End of the tour: what the review concludes</h4>
        <span className="explain-spacer" />
        {verdict && <VerdictBadge kind={verdict.kind} text={verdict.text} />}
        <CountChips counts={counts} />
      </div>
      {summary ? (
        <div className="explain-finish-summary" data-origin="agent">
          <SkepticMark size={12} />
          {/* The review file's own Markdown: raw HTML dropped, never rendered */}
          <SafeMarkdown html="drop">{summary}</SafeMarkdown>
        </div>
      ) : (
        <p className="explain-meta">
          {reviewFile === null || reviewFile === undefined
            ? 'Not reviewed yet: no summary to end on.'
            : 'The review file has no Summary section.'}
        </p>
      )}
    </section>
  )
}

/**
 * Explain (UI-9, docs/design/explain-mode.md §3 to §7): the PR read through its impacted flows. The plan's stories on
 * the left, the story's call tree and its map, and below them the step: its change beside what the review says. The
 * tree, the map and the diff move together (the three-way sync), the URL keeps the story and the node, and the
 * agent's explanation, asked for with a click, is read in place on the tree's methods and calls.
 */
export default function ExplainView({ pr, search, onSearch, elk }: ExplainViewProps) {
  const outer = useCodeRefResolver()
  const client = useQueryClient()
  const prQuery = usePr(pr)
  const planQuery = usePlan(pr)
  const detail = prQuery.data ?? undefined
  const prHead = detail?.head ?? detail?.heads?.[0]?.head
  const plan = planQuery.data?.kind === 'found' ? planQuery.data.plan : undefined
  const head = plan?.head
  const mergeBase = detail?.heads?.find((h) => h.head === head)?.mergeBase ?? detail?.mergeBase
  const annotations = useAnnotationPage(pr, prHead)
  const hints = usePrHints(pr, prHead)
  const findings = usePrFindings(pr)
  const explanationQuery = useExplanation(pr)
  const explanation =
    explanationQuery.data?.kind === 'found' ? explanationQuery.data.explanation : undefined

  // Once a running explanation ends, its stage notes reach the annotation page too
  const wasRunning = useRef(false)
  useEffect(() => {
    const running = isRunning(explanation)
    if (wasRunning.current && !running) refreshAnnotations(client, pr)
    wasRunning.current = running
  }, [explanation, client, pr])

  const stories = useMemo(
    () => [...(plan?.stories ?? [])].sort((a, b) => a.position - b.position),
    [plan],
  )
  const units = useMemo(() => plan?.units ?? [], [plan])
  const unitRisk = useMemo(() => new Map(units.map((u) => [u.id, u.risk])), [units])
  const items = useMemo(() => annotations.page?.items ?? [], [annotations.page])
  const locations = useMemo(() => nodeLocations(units, items), [units, items])
  const placements = useMemo(() => {
    const out = new Map<string, Placement>()
    for (const story of stories) out.set(story.id, placeAnnotations(story, items, locations))
    return out
  }, [stories, items, locations])
  const counts = useMemo(() => {
    const out = new Map<string, SeverityCounts>()
    for (const [id, placement] of placements) out.set(id, storyCounts(placement))
    return out
  }, [placements])

  const story: Story | undefined = stories.find((s) => s.id === search.story) ?? stories[0]
  const order = useMemo(() => (story ? stepOrder(story, unitRisk) : []), [story, unitRisk])
  const node = (story && nodeAt(story, search.node)) ?? (story && nodeAt(story, order[0]))
  const storyAt = story ? stories.indexOf(story) : -1

  const locate = useCallback(
    (symbol: string) => locatedRef(head, symbol, locations.get(symbol), mergeBase),
    [head, locations, mergeBase],
  )
  /** The place a node stands for: its symbol's lines, or the first file of a story with no call graph. */
  const refOf = useCallback(
    (of: Story, index: number): CodeRef | undefined => {
      const n = nodeAt(of, index)
      if (!n) return undefined
      if (n.symbol) return locate(n.symbol)
      const file = of.files?.[0]
      return head && file ? buildCodeRef({ commit: head, side: 'HEAD', path: file }) : undefined
    },
    [locate, head],
  )

  /**
   * A symbol's place as the diff can show it (§7: "the diff hunks if it changed"): its lines when a hunk shows them,
   * else its file's card in the diff, so stepping never leaves the PR page for the code screen. A file the PR does not
   * change keeps its lines: the workspace opens it read-only in the centre pane.
   */
  const inDiff = useCallback(
    async (ref: CodeRef): Promise<CodeRef> => {
      if (!ref.path || !ref.lines) return ref
      const path = ref.path
      try {
        const diff = await client.fetchQuery({
          queryKey: diffKeys.diff(pr, prHead, path),
          queryFn: () => fetchFileDiff(pr, prHead, path),
        })
        if (linesInHunks(diff.hunks, ref)) return ref
        const file = { commit: ref.commit, side: ref.side, path }
        return buildCodeRef(ref.symbol ? { ...file, symbol: ref.symbol } : file) ?? ref
      } catch {
        return ref
      }
    },
    [client, pr, prHead],
  )
  const go = useCallback(
    (to: Story, index: number, moveDiff: boolean) => {
      onSearch({ ...search, tab: 'explain', story: to.id, node: index }, { replace: true })
      if (!moveDiff) return
      const ref = refOf(to, index)
      if (ref) void inDiff(ref).then((at) => outer.open(at))
    },
    [onSearch, search, refOf, outer, inDiff],
  )
  const select = useCallback(
    (index: number, moveDiff = true) => {
      if (story) go(story, index, moveDiff)
    },
    [story, go],
  )
  const selectStory = useCallback(
    (id: string) => {
      const to = stories.find((s) => s.id === id)
      if (!to) return
      const first = stepOrder(to, unitRisk)[0]
      if (first !== undefined) go(to, first, true)
    },
    [stories, unitRisk, go],
  )

  // A reference opened inside Explain (a tree node, a citation) selects its node: the diff moves by the open itself
  const resolver = useExplainResolver(
    outer,
    locate,
    (ref) => {
      if (!story || !ref.symbol || ref.callee) return
      const hit = story.tree.find((n) => n.symbol === ref.symbol)
      if (hit && hit.index !== node?.index) select(hit.index, false)
    },
    inDiff,
  )

  // Moving in the diff or the code selects the node whose symbol holds the cursor, in this story first
  useDiffCursor((cursor: Cursor) => {
    if (!story) return
    const here = enclosingNode(story, locations, cursor)
    if (here) {
      if (here.index !== node?.index) select(here.index, false)
      return
    }
    for (const other of stories) {
      const there = enclosingNode(other, locations, cursor)
      if (there) {
        go(other, there.index, false)
        return
      }
    }
  }, search.file)

  // ---- Stepping (§3): across the end of a story into the next one
  const neighbour = (by: 1 | -1): { story: Story; index: number } | undefined => {
    if (!story) return undefined
    const within = stepFrom(order, node?.index, by)
    if (within !== undefined) return { story, index: within }
    const next = stories[storyAt + by]
    if (!next) return undefined
    const steps = stepOrder(next, unitRisk)
    const index = by > 0 ? steps[0] : steps[steps.length - 1]
    return index === undefined ? undefined : { story: next, index }
  }
  const step = (by: 1 | -1) => {
    const to = neighbour(by)
    if (to) go(to.story, to.index, true)
  }
  const changeStory = (by: 1 | -1) => {
    const next = stories[storyAt + by]
    if (next) selectStory(next.id)
  }
  const openStep = () => {
    if (story && node) {
      const ref = refOf(story, node.index)
      if (ref) void inDiff(ref).then((at) => outer.open(at))
    }
  }
  const ready = story !== undefined && node !== undefined
  useShortcut('arrowright', () => step(1), {
    scope: SCOPE,
    description: 'Next step',
    enabled: ready,
  })
  useShortcut('arrowleft', () => step(-1), {
    scope: SCOPE,
    description: 'Previous step',
    enabled: ready,
  })
  useShortcut('arrowdown', () => changeStory(1), {
    scope: SCOPE,
    description: 'Next story',
    enabled: ready,
  })
  useShortcut('arrowup', () => changeStory(-1), {
    scope: SCOPE,
    description: 'Previous story',
    enabled: ready,
  })
  useShortcut('enter', openStep, {
    scope: SCOPE,
    description: 'Open the step in the diff',
    enabled: ready,
  })
  useShortcut('escape', () => onSearch({ ...search, tab: undefined }, { replace: true }), {
    scope: SCOPE,
    description: 'Back to the workspace',
  })

  const actions = useMemo<AnnotationActions>(
    () => ({
      openFinding: (key: string) =>
        onSearch({ ...search, tab: undefined, finding: key, file: undefined, line: undefined }),
      findings: new Map((findings.data ?? []).map((f) => [f.key, f])),
      hints: new Map((hints.data ?? []).map((h) => [h.id, h])),
      threads: new Map(),
    }),
    [onSearch, search, findings.data, hints.data],
  )

  const placement = story ? placements.get(story.id) : undefined
  const explained = story ? explanation?.stories.find((s) => s.story === story.id) : undefined
  const stage = useMemo(
    () => (story ? placeStageNotes(story, explained) : undefined),
    [story, explained],
  )
  const stale = explanation !== undefined && outOfDateReasons(explanation, prHead).length > 0
  const findingsByNode = useMemo(() => {
    const out = new Map<number, NodeFinding[]>()
    for (const [index, at] of placement?.nodes ?? []) {
      const list = at.here.flatMap((a): NodeFinding[] =>
        a.data.kind === 'finding' && (a.status.state === 'OPEN' || a.status.state === 'REGRESSED')
          ? [{ key: a.owner.id, severity: a.data.severity, title: a.title }]
          : [],
      )
      if (list.length > 0) out.set(index, list)
    }
    return out
  }, [placement])
  const graph = useMemo(
    () => (story ? storyMap(story, { locations, findings: findingsByNode }) : undefined),
    [story, locations, findingsByNode],
  )

  if (planQuery.isLoading || prQuery.isLoading) {
    return <p className="explain-loading">Loading the plan...</p>
  }
  if (!plan) {
    return (
      <EmptyState title="Nothing to explain yet" icon="workflow" compact>
        Explain reads the PR through the plan&apos;s stories, and the analysis has not run for this
        PR yet. It runs after the PR is indexed.
      </EmptyState>
    )
  }
  if (!story || !node) {
    return (
      <EmptyState title="No stories" icon="workflow" compact>
        The plan has no stories: it was made before stories existed, or the PR changes nothing the
        analysis reads.
      </EmptyState>
    )
  }

  const stepAt = order.indexOf(node.index)
  const last = neighbour(1) === undefined
  const elsewhere = placement?.elsewhere ?? []

  return (
    <CodeRefResolverContext.Provider value={resolver}>
      <AnnotationActionsContext.Provider value={actions}>
        <div className="explain" data-story={story.id} data-node={node.index}>
          <div className="explain-head">
            <h2 className="explain-title">Explain</h2>
            <span className="explain-meta">
              Story {storyAt + 1} of {stories.length}
            </span>
            {planIsBehind(plan, prHead) && (
              <span className="explain-behind">
                The plan is of an older head ({plan.head.slice(0, 7)}): stories may have moved
              </span>
            )}
            <span className="explain-spacer" />
            <span className="explain-keys explain-meta">
              ← → step · ↑ ↓ story · Enter diff · Esc back
            </span>
          </div>
          <div className="explain-top">
            <div className="explain-left">
              <h3 className="explain-section">What this PR does</h3>
              <ExplainStories
                stories={stories}
                hints={hints.data ?? []}
                selected={story.id}
                onSelect={selectStory}
                counts={counts}
              />
              <ExplanationPanel
                pr={pr}
                head={prHead}
                answer={explanationQuery.data}
                loading={explanationQuery.isLoading}
                failed={explanationQuery.isError}
                story={story.id}
                unplaced={stage?.unplaced.length ?? 0}
              />
            </div>
            <div className="explain-graph">
              <section className="explain-tree-pane" aria-label="Call tree">
                <h3 className="explain-section">Call tree</h3>
                <ExplainTree
                  story={story}
                  head={head}
                  selected={node.index}
                  onSelect={(index) => select(index)}
                  annotations={placement?.nodes ?? new Map()}
                  notes={stage?.nodes ?? new Map()}
                  refs={explanation?.refs}
                  stale={stale}
                />
                {elsewhere.length > 0 && (
                  <details className="explain-elsewhere">
                    <summary>Elsewhere on this story&apos;s files: {elsewhere.length}</summary>
                    <ul className="ann-rows">
                      {elsewhere.map((a) => {
                        const spec = kindSpec(a.kind)
                        const Row = spec.renderers.Row
                        return <Row key={a.id} annotation={a} spec={spec} />
                      })}
                    </ul>
                  </details>
                )}
              </section>
              <section className="explain-map-pane" aria-label="Map">
                <h3 className="explain-section">Map</h3>
                <ExplainMap
                  graph={graph}
                  selected={mapId(story, node)}
                  onSelect={(id) => {
                    const hit = story.tree.find((n) => mapId(story, n) === id)
                    if (hit) select(hit.index)
                  }}
                  {...(elk ? { elk } : {})}
                />
              </section>
            </div>
          </div>
          <StepView
            pr={pr}
            head={head}
            story={story}
            node={node}
            located={node.symbol ? locations.get(node.symbol) : undefined}
            step={stepAt >= 0 ? { at: stepAt + 1, of: order.length } : undefined}
            crumbs={breadcrumb(story, node.index, unitRisk)}
            onSelect={(index) => select(index)}
            onStep={step}
            canStep={{ back: neighbour(-1) !== undefined, forward: !last }}
            onOpen={openStep}
            annotations={placement?.nodes.get(node.index)}
            notes={stage?.nodes.get(node.index)}
            refs={explanation?.refs}
            stale={stale}
          />
          {last && <Finish pr={pr} />}
        </div>
      </AnnotationActionsContext.Provider>
    </CodeRefResolverContext.Provider>
  )
}
