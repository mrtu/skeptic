import { createFileRoute, useNavigate } from '@tanstack/react-router'
import { useQuery } from '@tanstack/react-query'
import { useCallback, useMemo, useRef, useState, type FormEvent } from 'react'
import { apiClient } from '../api/client'
import type { components, paths } from '../api/schema'
import {
  SymbolPanel,
  trail,
  TrailBar,
  trailHref,
  useFollow,
  type CodePosition,
  type PanelFocus,
  type TrailEntry,
} from '../features/code'
import { DiffWorkspace, type DiffActions } from '../features/diff'
import {
  AddFindingForm,
  FindingActions,
  PendingEditsBar,
  type ReadOnlyReason,
  type Selection,
} from '../features/edits'
import { useEditsBlocked } from '../features/flags/useFeatures'
import { FindingsList, FindingPanel, ReviewFile } from '../features/review/components'
import { countsTitle, openCounts } from '../features/review/counts'

type ReviewFileJson =
  paths['/api/prs/{n}/review-file']['get']['responses']['200']['content']['application/json']
type ChangedFile = components['schemas']['ChangedFile']

export const Route = createFileRoute('/prs/$number')({
  component: PrReviewPage,
})

/** Why export is off for a lint-failing review file. The errors quote the file and stay text nodes. */
function readOnlyReason(file: ReviewFileJson | null | undefined): ReadOnlyReason | undefined {
  if (!file?.readOnly) return undefined
  return {
    reason: 'The review file fails the linter, so it is read-only until a review job fixes it',
    errors: file.lint.errors,
  }
}

function PrReviewPage() {
  const { number } = Route.useParams()
  const prNumber = Number(number)
  const [selectedFindingKey, setSelectedFindingKey] = useState<string | undefined>()
  const [adding, setAdding] = useState<Selection | undefined>()
  // W-1: while the linter refuses a human pass, no edit is taken and nothing is exported
  const editsBlocked = useEditsBlocked()
  // Code navigation from the focused file (UI-4, DESIGN §11.2): the trail and the symbol panel in the sidebar
  const navigate = useNavigate()
  const [symbolTarget, setSymbolTarget] = useState<CodePosition>()
  const [symbolFocus, setSymbolFocus] = useState<PanelFocus>()
  // Where the cursor last was in the diff, for the trail entry this page leaves behind
  const cursor = useRef<CodePosition | undefined>(undefined)
  const { follow, cancel } = useFollow((position: CodePosition) => setSymbolTarget(position))
  // The PR's head and its merge-base, once loaded: a place at the head compares with the merge-base (N21-8)
  const shas = useRef<{ head?: string; mergeBase?: string }>({})
  // A jump from the diff keeps this page on the trail and in the browser history, so Back returns here (UI4-4)
  const toCode = useCallback(
    (location: TrailEntry) => {
      const here = cursor.current
      trail.visit({
        pr: prNumber,
        sha: here?.sha ?? location.sha,
        path: here?.path ?? '',
        ...(here ? { line: here.line } : {}),
      })
      const { head, mergeBase } = shas.current
      const base =
        location.base ?? (head && mergeBase && location.sha === head ? mergeBase : undefined)
      const entry = base ? { ...location, base } : location
      trail.visit(entry)
      void navigate({ href: trailHref(entry) })
    },
    [navigate, prNumber],
  )
  // A trail click: the trail has moved already, the browser history gets a new entry
  const toTrailEntry = useCallback(
    (entry: TrailEntry) => void navigate({ href: trailHref(entry) }),
    [navigate],
  )
  const code = useMemo<
    Pick<DiffActions, 'navigateCode' | 'showSymbol' | 'followCursor' | 'addFinding'>
  >(
    () => ({
      navigateCode: (location) => toCode(location),
      showSymbol: (action, position) => {
        cancel()
        cursor.current = position
        setSymbolTarget(position)
        if (action !== 'symbol') {
          setSymbolFocus((was) => ({ section: action, nonce: (was?.nonce ?? 0) + 1 }))
        }
      },
      // The panel follows the cursor once it rests, as on the code screen
      followCursor: (position) => {
        cursor.current = position
        follow(position)
      },
      ...(editsBlocked === undefined ? { addFinding: setAdding } : {}),
    }),
    [toCode, editsBlocked, follow, cancel],
  )

  const { data: pr, isLoading: prLoading } = useQuery({
    queryKey: ['pr', prNumber],
    queryFn: async () => {
      const { data } = await apiClient.GET('/api/prs/{n}', {
        params: { path: { n: prNumber } },
      })
      return data ?? null
    },
  })

  const { data: reviewFile } = useQuery({
    queryKey: ['reviewFile', prNumber],
    queryFn: async () => {
      const { data } = await apiClient.GET('/api/prs/{n}/review-file', {
        params: { path: { n: prNumber } },
      })
      return data ?? null
    },
    enabled: !!pr,
  })

  const { data: findings = [] } = useQuery({
    queryKey: ['findings', prNumber],
    queryFn: async () => {
      const { data, error } = await apiClient.GET('/api/prs/{n}/findings', {
        params: { path: { n: prNumber } },
      })
      if (error || !data) throw new Error('Could not load the findings')
      return data
    },
    enabled: !!pr,
  })

  const selectedFinding = findings.find((f) => f.key === selectedFindingKey)

  if (prLoading) {
    return <div>Loading PR...</div>
  }

  if (!pr) {
    return <div>PR not found</div>
  }

  const head = pr.head ?? pr.heads[0]?.head
  const mergeBase = pr.heads.find((h) => h.head === head)?.mergeBase ?? pr.mergeBase
  shas.current = { head, mergeBase }

  return (
    <div className="pr-review-page">
      <header className="pr-header">
        <h1>
          PR #{pr.number}: {pr.title}
        </h1>
        <div className="pr-meta">
          <span>Author: {pr.author}</span> · <span>State: {pr.state}</span> ·{' '}
          <span>Review state: {pr.reviewState}</span>
          {/* The app sends no counts yet (first look, 2026-12-10): counted from the findings shown below */}
          <span className="count-badge">
            {' '}
            · {countsTitle(pr.findingCounts ?? openCounts(findings))}
          </span>
        </div>
        {pr.body && <p className="pr-body">{pr.body}</p>}
      </header>

      <PendingEditsBar
        pr={prNumber}
        findings={findings}
        readOnly={readOnlyReason(reviewFile)}
        blocked={editsBlocked}
      />

      {reviewFile && (
        <details className="pr-review-file">
          <summary>Review file</summary>
          <ReviewFile raw={reviewFile.raw} metadata={reviewFile.metadata} />
        </details>
      )}

      {editsBlocked === undefined && (
        <details className="pr-add-finding" open={adding !== undefined}>
          <summary>Add a finding</summary>
          {adding ? (
            <AddFindingForm
              key={`${adding.path}:${adding.side}:${adding.lines.start}-${adding.lines.end}`}
              pr={prNumber}
              selection={adding}
              onAdded={(finding) => {
                setAdding(undefined)
                setSelectedFindingKey(finding.key)
              }}
              onCancel={() => setAdding(undefined)}
            />
          ) : (
            <SelectionPicker pr={prNumber} head={head} onPick={setAdding} />
          )}
        </details>
      )}

      <div className={`pr-content${selectedFinding ? ' with-panel' : ''}`}>
        <DiffWorkspace
          pr={prNumber}
          head={head}
          mergeBase={mergeBase}
          selectedFindingKey={selectedFindingKey}
          onOpenFinding={setSelectedFindingKey}
          code={code}
          sidebar={
            <>
              <FindingsList
                findings={findings}
                selectedKey={selectedFindingKey}
                onSelectFinding={setSelectedFindingKey}
              />
              <TrailBar onGo={toTrailEntry} />
              <SymbolPanel
                target={symbolTarget}
                focus={symbolFocus}
                onNavigate={(location) => toCode(location)}
              />
            </>
          }
        />

        {selectedFinding && (
          <aside className="side-panel" aria-label="Finding">
            <button type="button" onClick={() => setSelectedFindingKey(undefined)}>
              Close
            </button>
            <FindingPanel finding={selectedFinding} />
            <FindingActions pr={prNumber} finding={selectedFinding} blocked={editsBlocked} />
          </aside>
        )}
      </div>
    </div>
  )
}

interface SelectionPickerProps {
  pr: number
  head: string | undefined
  onPick: (selection: Selection) => void
}

/** Picks the lines a new finding goes on: a changed file, a side and a line range. */
function SelectionPicker({ pr, head, onPick }: SelectionPickerProps) {
  const { data: files = [] } = useQuery({
    queryKey: ['prFiles', pr, head ?? 'latest'],
    queryFn: async (): Promise<ChangedFile[]> => {
      const { data, error } = await apiClient.GET('/api/prs/{n}/files', {
        params: { path: { n: pr }, query: head ? { head } : {} },
      })
      if (error || !data) throw new Error('Could not load the changed files')
      return data
    },
  })
  const [path, setPath] = useState('')
  const [side, setSide] = useState<Selection['side']>('HEAD')
  const [start, setStart] = useState('')
  const [end, setEnd] = useState('')

  const chosen = path || files[0]?.path || ''
  const from = Number(start)
  const to = end === '' ? from : Number(end)
  const valid =
    chosen !== '' && Number.isInteger(from) && from >= 1 && Number.isInteger(to) && to >= from

  const submit = (e: FormEvent) => {
    e.preventDefault()
    if (!valid) return
    onPick({ path: chosen, side, lines: { start: from, end: to }, ...(head ? { head } : {}) })
  }

  return (
    <form className="selection-picker" aria-label="Pick lines" onSubmit={submit}>
      <label>
        File{' '}
        <select value={chosen} onChange={(e) => setPath(e.target.value)}>
          {files.map((f) => (
            <option key={f.path} value={f.path}>
              {f.path}
            </option>
          ))}
        </select>
      </label>
      <label>
        Side{' '}
        <select value={side} onChange={(e) => setSide(e.target.value as Selection['side'])}>
          <option value="HEAD">head</option>
          <option value="BASE">base</option>
        </select>
      </label>
      <label>
        From line{' '}
        <input inputMode="numeric" value={start} onChange={(e) => setStart(e.target.value)} />
      </label>
      <label>
        To line <input inputMode="numeric" value={end} onChange={(e) => setEnd(e.target.value)} />
      </label>
      <button type="submit" disabled={!valid}>
        Continue
      </button>
    </form>
  )
}
