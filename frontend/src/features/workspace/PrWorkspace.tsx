import { useNavigate } from '@tanstack/react-router'
import { useQuery } from '@tanstack/react-query'
import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from 'react'
import { apiClient } from '../../api/client'
import type { components, paths } from '../../api/schema'
import { Button, Dialog, IconButton, Tabs, useGithubUrl, useShortcut, type TabItem } from '../../ui'
import {
  SymbolPanel,
  trail,
  TrailBar,
  trailHref,
  useFollow,
  type CodePosition,
  type PanelFocus,
  type TrailEntry,
} from '../code'
import { DiffWorkspace, type DiffActions } from '../diff'
import { usePrFiles, usePrFindings, usePrHints, usePrThreads, useSetViewed } from '../diff/api'
import type { RevealRequest, SelectionSource } from '../diff/components/DiffActions'
import { buildTree, filesInTreeOrder } from '../diff/model/tree'
import {
  badgesByPath,
  findingsNotOnPage,
  formatFilter,
  parseFilter,
  useAnnotationPage,
  type AnnotationFilter,
} from '../annotations'
import { AddFindingForm, PendingEditsBar, type ReadOnlyReason, type Selection } from '../edits'
import { useEditsBlocked } from '../flags/useFeatures'
import { ACTIVITY_TAB, useActivityTab } from '../history'
import {
  CodeRefResolverContext,
  parseCodeRef,
  RefNotice,
  useWorkspaceRefResolver,
  type CodeRef,
  type WorkspaceRefActions,
} from '../refs'
import { inDisplayOrder, ReviewFile } from '../review/components'
import { openCounts } from '../review/counts'
import { SafeMarkdown } from '../review/markdown'
import {
  FindingsPane,
  ReviewAtLabel,
  type MissedJump,
  type ReviewAt,
} from './components/FindingsPane'
import { Panes } from './components/Panes'
import { isPrNumber, NotSyncedPr } from './NotSyncedPr'
import { PrHeader } from './components/PrHeader'
import { SelectionPicker } from './components/SelectionPicker'
import { UnchangedFile } from './components/UnchangedFile'
import { usePaneLayout } from './layout'
import type { RightTab, WorkspaceSearch } from './search'
import { RepoTree } from './tree/RepoTree'
import type { TreeRow } from './tree/model'
import './workspace.css'

type Schemas = components['schemas']
type PrDetail = Schemas['PrDetail']
type Finding = Schemas['Finding']
type Anchor = Schemas['Anchor']
type ReviewFileJson =
  paths['/api/prs/{n}/review-file']['get']['responses']['200']['content']['application/json']

export interface PrWorkspaceProps {
  number: number
  search: WorkspaceSearch
  /** Moves to a new workspace state: the route writes it into the URL search. */
  onSearch: (next: WorkspaceSearch, options?: { replace?: boolean }) => void
  /** Buttons for the header line, filled by later packages (re-review, the GitHub draft). */
  actions?: ReactNode
  /** Right-pane tabs after Findings, before Symbol: Review and Agent (UX-9, UX-10). */
  extraTabs?: readonly TabItem[]
  /** A line under the header, such as the freshness bar (UX-9). */
  banner?: ReactNode
  /** The left pane's top, above the files: the Plan panel (UI-8). */
  sidebarTop?: ReactNode
  /**
   * The review shown is from an older head, or is the previous run while a new one runs (UX §1.4): the findings and
   * the diff's zones say "at <sha>", and the previous run is dimmed.
   */
  reviewAt?: ReviewAt
}

const SCOPE = 'PR workspace'
/** How long after a jump the scroll it causes leaves the selection alone. */
const JUMP_SETTLE_MS = 1000

/** Why export is off for a lint-failing review file. The errors quote the file and stay text nodes. */
function readOnlyReason(file: ReviewFileJson | null | undefined): ReadOnlyReason | undefined {
  if (!file?.readOnly) return undefined
  return {
    reason: 'The review file fails the linter, so it is read-only until a review job fixes it',
    errors: file.lint.errors,
  }
}

/**
 * The zone a jump to a finding's anchor lands on: the finding's zone of that anchor. An anchor that is not one of the
 * finding's (`index` -1: a proposal's evidence, a move's target) has no zone, so the diff reveals its lines (wave THR
 * review, T6-4), rather than missing a zone that does not exist.
 */
export function revealZone(key: string | undefined, index: number): string | undefined {
  return key && index >= 0 ? `finding:${key}:${index}` : undefined
}

/** The PR page (UX §1.1): loads the PR, then the workspace. */
export function PrWorkspace(props: PrWorkspaceProps) {
  const { number } = props
  const { data: pr, isLoading } = useQuery({
    queryKey: ['pr', number],
    queryFn: async () => {
      const { data } = await apiClient.GET('/api/prs/{n}', {
        params: { path: { n: number } },
      })
      return data ?? null
    },
    enabled: isPrNumber(number),
  })
  if (isLoading) return <p className="ws-loading">Loading the PR...</p>
  // An unsynced PR answers 404 "not synced": the page offers to sync it, then to review it (UX-12)
  if (!pr) return <NotSyncedPr number={number} />
  return <Workspace {...props} pr={pr} />
}

function sameSearch(a: WorkspaceSearch, b: WorkspaceSearch): boolean {
  return (
    a.file === b.file &&
    a.line === b.line &&
    a.finding === b.finding &&
    a.tab === b.tab &&
    a.ref === b.ref &&
    a.ann === b.ann
  )
}

function primaryAnchor(finding: Finding): { anchor: Anchor; index: number } | undefined {
  const index = finding.anchors.findIndex((a) => a.role === 'PRIMARY')
  const at = index >= 0 ? index : 0
  const anchor = finding.anchors[at]
  return anchor ? { anchor, index: at } : undefined
}

function Workspace({
  number,
  pr,
  search,
  onSearch,
  actions,
  extraTabs = [],
  banner,
  sidebarTop,
  reviewAt,
}: PrWorkspaceProps & { pr: PrDetail }) {
  const head = pr.head ?? pr.heads[0]?.head
  const mergeBase = pr.heads.find((h) => h.head === head)?.mergeBase ?? pr.mergeBase
  const githubUrl = useGithubUrl()
  const navigate = useNavigate()
  const editsBlocked = useEditsBlocked()

  const files = usePrFiles(number, head)
  const findings = usePrFindings(number)
  const hints = usePrHints(number, head)
  const threads = usePrThreads(number, head)
  // The annotation page (REF-3): before the code locator's hook, which then reads it rather than asking again
  const annotations = useAnnotationPage(number, head)
  const setViewed = useSetViewed(number, head)
  const { data: reviewFile } = useQuery({
    queryKey: ['reviewFile', number],
    queryFn: async () => {
      const { data } = await apiClient.GET('/api/prs/{n}/review-file', {
        params: { path: { n: number } },
      })
      return data ?? null
    },
  })

  const [layout, setLayout] = usePaneLayout('pr')
  const [activePath, setActivePath] = useState<string | undefined>(search.file)
  // Whether the selection last came from scrolling the diff, which never opens a closed folder in the tree
  const [scrolledTo, setScrolledTo] = useState(false)
  const [reveal, setReveal] = useState<RevealRequest>()
  const [missed, setMissed] = useState<MissedJump>()
  const [adding, setAdding] = useState<Selection>()
  const [picking, setPicking] = useState(false)
  const [descriptionOpen, setDescriptionOpen] = useState(false)
  const [reviewFileOpen, setReviewFileOpen] = useState(false)
  const nonce = useRef(0)
  const treeRef = useRef<HTMLUListElement>(null)

  const changed = files.data
  const changedPaths = useMemo(() => new Set((changed ?? []).map((f) => f.path)), [changed])
  const ordered = useMemo(() => filesInTreeOrder(buildTree(changed ?? [])), [changed])
  const annotationFilter = useMemo(() => parseFilter(search.ann), [search.ann])
  // The tree's badges by kind and severity, under the same filter as the diff (§3.2)
  const items = useMemo(
    () =>
      annotations.page
        ? [...annotations.page.items, ...findingsNotOnPage(annotations.page, findings.data, head)]
        : undefined,
    [annotations.page, findings.data, head],
  )
  const badges = useMemo(
    () => (items ? badgesByPath(items, annotationFilter) : undefined),
    [items, annotationFilter],
  )
  const findingOrder = useMemo(() => inDisplayOrder(findings.data ?? []), [findings.data])
  const counts = pr.findingCounts ?? openCounts(findings.data ?? [])
  const unchangedFile =
    search.file !== undefined && changed !== undefined && !changedPaths.has(search.file)
      ? search.file
      : undefined

  // ---- Jumps (P9): the tree, the findings pane, the shortcuts and the URL all go through these
  // A jump selects its file, and the scroll it causes does not take the selection elsewhere for a moment
  const followAfter = useRef(0)
  const select = useCallback((path: string) => {
    setActivePath(path)
    setScrolledTo(false)
    followAfter.current = Date.now() + JUMP_SETTLE_MS
  }, [])
  const followScroll = useCallback((path: string) => {
    if (Date.now() < followAfter.current) return
    setActivePath(path)
    setScrolledTo(true)
  }, [])

  const jumpToFile = useCallback(
    (path: string, focus = false) => {
      select(path)
      setReveal({ path, ...(focus ? { focus } : {}), nonce: ++nonce.current })
    },
    [select],
  )

  const jumpToAnchor = useCallback(
    (key: string | undefined, anchor: Anchor, index: number, zone?: string) => {
      if (!changedPaths.has(anchor.path)) {
        if (key) {
          setMissed({ key, reason: 'not-in-diff', anchor })
        }
        return
      }
      setMissed(undefined)
      select(anchor.path)
      setReveal({
        path: anchor.path,
        zone: zone ?? revealZone(key, index),
        lines: { side: anchor.side, start: anchor.lines.start, end: anchor.lines.end },
        nonce: ++nonce.current,
      })
    },
    [changedPaths, select],
  )

  const jumpToFinding = useCallback(
    (finding: Finding) => {
      const primary = primaryAnchor(finding)
      if (!primary) {
        setMissed({ key: finding.key, reason: 'no-anchor' })
        return
      }
      jumpToAnchor(finding.key, primary.anchor, primary.index)
    },
    [jumpToAnchor],
  )

  // The URL is the state: a change that did not come from this page (back, forward, a link) jumps as well. The
  // page's own changes are recorded as handled before they reach the URL, so they do not jump twice
  const handled = useRef<WorkspaceSearch | undefined>(undefined)
  const go = useCallback(
    (next: WorkspaceSearch, options?: { replace?: boolean }) => {
      handled.current = next
      onSearch(next, options)
    },
    [onSearch],
  )
  // `?finding=` takes a key or the review file's id (`18315-W1`), as the live trace links a submitted finding (UX-7)
  const urlFinding = useMemo(
    () =>
      search.finding === undefined
        ? undefined
        : (findings.data?.find((f) => f.key === search.finding) ??
          findings.data?.find((f) => f.fileId === search.finding)),
    [findings.data, search.finding],
  )
  const selectedKey = urlFinding?.key ?? search.finding
  const ready = changed !== undefined && findings.data !== undefined
  useEffect(() => {
    if (!ready) return
    const was = handled.current
    if (was && sameSearch(was, search)) return
    handled.current = search
    const ref = search.ref !== undefined ? parseCodeRef(search.ref) : undefined
    if (ref && search.ref !== was?.ref) {
      // A link to a reference (§2.5): the same place a click on it opens, without a history entry of its own
      void refResolver.open(ref, { replace: true })
    } else if (search.finding && search.finding !== was?.finding) {
      if (urlFinding) jumpToFinding(urlFinding)
    } else if (search.file && search.file !== was?.file && changedPaths.has(search.file)) {
      jumpToFile(search.file)
    }
    // Only on a change of the URL, or once the data is there
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [ready, search.file, search.finding, search.line, search.tab, search.ref])

  const selectFinding = useCallback(
    (key: string, from: SelectionSource = 'pane') => {
      const finding = findings.data?.find((f) => f.key === key)
      if (from === 'pane' && selectedKey === key && !unchangedFile) {
        // A second click closes it
        go({ ...search, finding: undefined })
        return
      }
      // A zone focused in the diff (Tab, a click) moves the selection without a history entry of its own (U8-4)
      go(
        { ...search, finding: key, file: undefined, line: undefined, tab: undefined },
        { replace: from === 'diff' },
      )
      if (from === 'pane' && finding) jumpToFinding(finding)
    },
    [findings.data, search, go, jumpToFinding, unchangedFile, selectedKey],
  )

  const openFromTree = useCallback(
    (row: TreeRow) => {
      if (row.kind !== 'FILE' && row.kind !== 'LINK') return
      if (changedPaths.has(row.path)) {
        // The diff goes to the file and focuses it: the editor, with code navigation (S2)
        go({ ...search, file: row.path, line: undefined })
        jumpToFile(row.path, true)
      } else {
        go({ ...search, file: row.path, line: undefined })
      }
    },
    [changedPaths, search, go, jumpToFile],
  )

  const backToDiff = useCallback(
    () => go({ ...search, file: undefined, line: undefined }),
    [search, go],
  )

  const setTab = useCallback(
    (tab: string) => go({ ...search, tab: tab as RightTab }, { replace: true }),
    [search, go],
  )

  // ---- Code navigation (UI-4): the trail and the symbol panel, as before
  const [symbolTarget, setSymbolTarget] = useState<CodePosition>()
  const [symbolFocus, setSymbolFocus] = useState<PanelFocus>()
  const cursor = useRef<CodePosition | undefined>(undefined)
  const { follow, cancel } = useFollow((position: CodePosition) => setSymbolTarget(position))
  // A jump from the diff keeps this page on the trail and in the browser history, so Back returns here (UI4-4)
  const toCode = useCallback(
    (location: TrailEntry) => {
      const here = cursor.current
      trail.visit({
        pr: number,
        sha: here?.sha ?? location.sha,
        path: here?.path ?? '',
        ...(here ? { line: here.line } : {}),
      })
      const base =
        location.base ?? (head && mergeBase && location.sha === head ? mergeBase : undefined)
      const entry = base ? { ...location, base } : location
      trail.visit(entry)
      void navigate({ href: trailHref(entry) })
    },
    [navigate, number, head, mergeBase],
  )
  // ---- Code references (REF-2): every rendered reference opens through this one resolver (§2.4, §2.5)
  const refActions = useMemo<WorkspaceRefActions>(
    () => ({
      reveal: (at: CodeRef, zone: string | undefined) => {
        setMissed(undefined)
        // The diff is hidden behind an unchanged file: show it again
        if (unchangedFile !== undefined) go({ ...search, file: undefined, line: undefined })
        select(at.path!)
        setReveal({
          path: at.path!,
          zone,
          ...(at.lines
            ? { lines: { side: at.side, start: at.lines.start, end: at.lines.end } }
            : {}),
          nonce: ++nonce.current,
        })
      },
      openFile: (at: CodeRef, replace: boolean) =>
        go({ ...search, file: at.path, line: at.lines?.start, ref: undefined }, { replace }),
      openCodeScreen: (href: string, newTab: boolean, replace: boolean) => {
        if (newTab) {
          window.open(href, '_blank', 'noopener,noreferrer')
          return
        }
        // Back returns to this page, as from the diff's own jumps (UI4-4)
        trail.visit({ pr: number, sha: head ?? '', path: '' })
        void navigate({ href, replace })
      },
    }),
    [unchangedFile, go, search, select, number, head, navigate],
  )
  const {
    resolver: refResolver,
    notice: refNotice,
    dismiss: dismissRefNotice,
  } = useWorkspaceRefResolver({
    pr: number,
    head,
    mergeBase,
    changed: changed ? changedPaths : undefined,
    actions: refActions,
  })
  // A notice about a file opened in the centre pane goes when the file does
  const shownNotice =
    refNotice &&
    (refNotice.destination.kind !== 'file' || refNotice.destination.at.path === unchangedFile)
      ? refNotice
      : undefined

  const toTrailEntry = useCallback(
    (entry: TrailEntry) => void navigate({ href: trailHref(entry) }),
    [navigate],
  )
  const showSymbol = useCallback(
    (action: Parameters<NonNullable<DiffActions['showSymbol']>>[0], position: CodePosition) => {
      cancel()
      cursor.current = position
      setSymbolTarget(position)
      if (action !== 'symbol') {
        setSymbolFocus((was) => ({ section: action, nonce: (was?.nonce ?? 0) + 1 }))
      }
      // The panel is in its own tab: a menu action shows it
      setTab('symbol')
    },
    [cancel, setTab],
  )
  const followCursor = useCallback(
    (position: CodePosition) => {
      cursor.current = position
      follow(position)
    },
    [follow],
  )
  const code = useMemo<
    Pick<DiffActions, 'navigateCode' | 'showSymbol' | 'followCursor' | 'addFinding'>
  >(
    () => ({
      navigateCode: (location) => toCode(location),
      showSymbol,
      followCursor,
      ...(editsBlocked === undefined
        ? {
            addFinding: (selection) => {
              setAdding(selection)
              setPicking(false)
              go({ ...search, tab: 'findings' }, { replace: true })
            },
          }
        : {}),
    }),
    [toCode, showSymbol, followCursor, editsBlocked, go, search],
  )

  // ---- Shortcuts (UX §1.7), off inside editors and inputs
  const step = (list: readonly string[], at: string | undefined, by: number) => {
    if (list.length === 0) return undefined
    const index = at === undefined ? -1 : list.indexOf(at)
    if (index < 0) return by > 0 ? list[0] : list[list.length - 1]
    return list[Math.min(list.length - 1, Math.max(0, index + by))]
  }
  const orderedPaths = useMemo(() => ordered.map((f) => f.path), [ordered])
  const moveFile = (by: number) => {
    const path = step(orderedPaths, activePath, by)
    if (!path) return
    // Stepping with j and k replaces the URL: Back leaves the page, not the steps (U8-4)
    go({ ...search, file: path, line: undefined }, { replace: true })
    jumpToFile(path)
  }
  const moveFinding = (by: number) => {
    const key = step(
      findingOrder.map((f) => f.key),
      selectedKey,
      by,
    )
    if (!key) return
    const finding = findingOrder.find((f) => f.key === key)!
    go(
      { ...search, finding: key, file: undefined, line: undefined, tab: undefined },
      { replace: true },
    )
    jumpToFinding(finding)
  }
  useShortcut('j', () => moveFile(1), { scope: SCOPE, description: 'Next file' })
  useShortcut('k', () => moveFile(-1), { scope: SCOPE, description: 'Previous file' })
  useShortcut('n', () => moveFinding(1), { scope: SCOPE, description: 'Next finding' })
  useShortcut('p', () => moveFinding(-1), { scope: SCOPE, description: 'Previous finding' })
  useShortcut(
    'v',
    () => {
      const file = changed?.find((f) => f.path === activePath)
      if (file) setViewed.mutate({ path: file.path, viewed: !file.viewed })
    },
    { scope: SCOPE, description: 'Mark the current file viewed, or not' },
  )
  useShortcut(
    't',
    () => {
      if (layout.leftCollapsed) setLayout({ leftCollapsed: false })
      // After the pane renders
      setTimeout(() => treeRef.current?.querySelector<HTMLElement>('[tabindex="0"]')?.focus())
    },
    { scope: SCOPE, description: 'Focus the file tree' },
  )
  useShortcut('[', () => setLayout((was) => ({ leftCollapsed: !was.leftCollapsed })), {
    scope: SCOPE,
    description: 'Show or hide the files pane',
  })
  useShortcut(']', () => setLayout((was) => ({ rightCollapsed: !was.rightCollapsed })), {
    scope: SCOPE,
    description: 'Show or hide the right pane',
  })

  // ---- The right pane
  const openFindings = (findings.data ?? []).filter(
    (f) => f.status === 'OPEN' || f.status === 'REGRESSED',
  ).length
  const addingNode = adding ? (
    <div className="pane-form">
      <AddFindingForm
        key={`${adding.path}:${adding.side}:${adding.lines.start}-${adding.lines.end}`}
        pr={number}
        selection={adding}
        onAdded={(finding) => {
          setAdding(undefined)
          go({ ...search, finding: finding.key })
        }}
        onCancel={() => setAdding(undefined)}
      />
    </div>
  ) : picking ? (
    <SelectionPicker
      files={ordered}
      head={head}
      onPick={(selection) => {
        setPicking(false)
        setAdding(selection)
      }}
      onCancel={() => setPicking(false)}
    />
  ) : null

  const activityTab = useActivityTab({
    pr: number,
    findings: findings.data ?? [],
    ...(editsBlocked !== undefined ? { blocked: editsBlocked } : {}),
    scope: SCOPE,
    onShow: () => {
      if (layout.rightCollapsed) setLayout({ rightCollapsed: false })
      setTab(ACTIVITY_TAB)
    },
  })
  const tabs: TabItem[] = [
    {
      id: 'findings',
      label: 'Findings',
      count: openFindings,
      content: (
        <FindingsPane
          pr={number}
          findings={findings.data ?? []}
          findingsError={findings.isError}
          hints={hints.data ?? []}
          threads={threads.data ?? []}
          selectedKey={selectedKey}
          onSelect={(key) => selectFinding(key, 'pane')}
          head={head}
          mergeBase={mergeBase}
          missed={missed}
          reviewAt={reviewAt}
          editsBlocked={editsBlocked}
          adding={addingNode}
          {...(editsBlocked === undefined
            ? {
                onAdd: () => {
                  setAdding(undefined)
                  setPicking(true)
                },
              }
            : {})}
        />
      ),
    },
    ...extraTabs,
    {
      id: 'symbol',
      label: 'Symbol',
      content: (
        <div className="symbol-pane">
          <TrailBar onGo={toTrailEntry} />
          <SymbolPanel target={symbolTarget} focus={symbolFocus} />
        </div>
      ),
    },
  ]
  // The PR's time line (THR-7): the sixth tab, `6`
  tabs.push(activityTab)
  const tabIds = tabs.map((t) => t.id)
  const selectTabAt = (index: number) => () => {
    const id = tabIds[index]
    if (!id) return
    if (layout.rightCollapsed) setLayout({ rightCollapsed: false })
    setTab(id)
  }
  useShortcut('1', selectTabAt(0), { scope: SCOPE, description: 'Right pane: first tab' })
  useShortcut('2', selectTabAt(1), { scope: SCOPE, description: 'Right pane: second tab' })
  useShortcut('3', selectTabAt(2), { scope: SCOPE, description: 'Right pane: third tab' })
  useShortcut('4', selectTabAt(3), { scope: SCOPE, description: 'Right pane: fourth tab' })
  useShortcut('5', selectTabAt(4), { scope: SCOPE, description: 'Right pane: fifth tab' })

  const paneToggles = (
    <>
      <IconButton
        size="sm"
        icon={layout.leftCollapsed ? 'sidebar-expand' : 'sidebar-collapse'}
        label={layout.leftCollapsed ? 'Show the files pane' : 'Hide the files pane'}
        onClick={() => setLayout((was) => ({ leftCollapsed: !was.leftCollapsed }))}
      />
      {reviewAt && <ReviewAtLabel at={reviewAt} what="Findings" />}
    </>
  )

  const centre = (
    <>
      {shownNotice && (
        <RefNotice
          key={shownNotice.nonce}
          notice={shownNotice}
          onDismiss={dismissRefNotice}
          onOpenCode={(href) => refActions.openCodeScreen(href, false, false)}
        />
      )}
      {unchangedFile && head && (
        <UnchangedFile
          sha={head}
          path={unchangedFile}
          line={search.line}
          onBack={backToDiff}
          onNavigate={(entry) => toCode(entry)}
          onAction={showSymbol}
          onCursor={followCursor}
        />
      )}
      <div className="ws-diff" hidden={unchangedFile !== undefined}>
        <DiffWorkspace
          pr={number}
          head={head}
          mergeBase={mergeBase}
          selectedFindingKey={selectedKey}
          onOpenFinding={selectFinding}
          code={code}
          onActiveChange={followScroll}
          reveal={reveal}
          onRevealMissed={(request) => {
            if (selectedKey && request.zone?.startsWith(`finding:${selectedKey}:`)) {
              setMissed({ key: selectedKey, reason: 'not-shown' })
            }
          }}
          toolbarStart={paneToggles}
          annotationFilter={annotationFilter}
          onAnnotationFilter={(next: AnnotationFilter) =>
            go({ ...search, ann: formatFilter(next) || undefined }, { replace: true })
          }
        />
      </div>
    </>
  )

  const left = (
    <div className="files-pane">
      {sidebarTop}
      <div className="pane-toolbar">
        <h2 className="pane-title">Files</h2>
        <span className="pane-toolbar-spacer" />
        <label className="changed-only">
          <input
            type="checkbox"
            checked={layout.changedOnly}
            onChange={(e) => setLayout({ changedOnly: e.target.checked })}
          />
          Changed only
        </label>
      </div>
      <div className="repo-tree-scroll">
        <RepoTree
          sha={head}
          changed={changed}
          badges={badges}
          selectedPath={unchangedFile ?? activePath}
          followingScroll={unchangedFile === undefined && scrolledTo}
          changedOnly={layout.changedOnly}
          onOpen={openFromTree}
          label="Files"
          navLabel="Files: the repository with the changed files"
          treeRef={treeRef}
        />
      </div>
    </div>
  )

  const right = (
    <div className="right-pane">
      <Tabs
        label="Review pane"
        tabs={tabs}
        selected={search.tab ?? 'findings'}
        onSelect={setTab}
        className="right-tabs"
      />
    </div>
  )

  return (
    <div className="pr-workspace" data-previous={reviewAt?.previous || undefined}>
      <PrHeader
        pr={pr}
        head={head}
        counts={counts}
        githubUrl={githubUrl}
        tools={
          <>
            {pr.body && (
              <IconButton
                size="sm"
                icon="info"
                label={descriptionOpen ? 'Hide the description' : 'Show the description'}
                aria-expanded={descriptionOpen}
                onClick={() => setDescriptionOpen(!descriptionOpen)}
              />
            )}
            {reviewFile && (
              <IconButton
                size="sm"
                icon="file"
                label="Review file"
                onClick={() => setReviewFileOpen(true)}
              />
            )}
          </>
        }
        actions={
          <>
            <PendingEditsBar
              pr={number}
              findings={findings.data ?? []}
              readOnly={readOnlyReason(reviewFile)}
              blocked={editsBlocked}
              shortcutScope={SCOPE}
            />
            {actions}
          </>
        }
      />
      {banner}
      {descriptionOpen && pr.body && (
        <div className="pr-body">
          {/* The PR's own Markdown from GitHub: raw HTML dropped, never rendered (FIX-23) */}
          <SafeMarkdown html="drop">{pr.body}</SafeMarkdown>
        </div>
      )}
      <CodeRefResolverContext.Provider value={refResolver}>
        <Panes
          layout={layout}
          onLayout={setLayout}
          left={left}
          leftLabel="Files"
          centre={centre}
          right={right}
          rightLabel="Review"
        />
      </CodeRefResolverContext.Provider>
      {layout.rightCollapsed && (
        <Button
          size="sm"
          className="ws-show-right"
          icon="sidebar-expand"
          onClick={() => setLayout({ rightCollapsed: false })}
        >
          Findings
        </Button>
      )}
      {reviewFile && (
        <Dialog
          open={reviewFileOpen}
          onClose={() => setReviewFileOpen(false)}
          title="Review file"
          width="lg"
        >
          <ReviewFile raw={reviewFile.raw} metadata={reviewFile.metadata} path={reviewFile.path} />
        </Dialog>
      )}
    </div>
  )
}
