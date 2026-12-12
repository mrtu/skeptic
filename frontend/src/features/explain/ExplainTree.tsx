import {
  useLayoutEffect,
  useRef,
  useState,
  type KeyboardEvent,
  type MouseEvent,
  type ReactNode,
} from 'react'
import { createPortal } from 'react-dom'
import { Icon } from '../../ui'
import { TreeBadges } from '../annotations/components'
import { kindSpec } from '../annotations/registry'
import type { Annotation } from '../annotations/types'
import { shortSymbol } from '../code/symbols'
import { CallTree } from '../plan/CallTree'
import { treeRows, type Story, type StoryNode } from '../plan/model'
import { revealInvisible } from '../review/markdown/text'
import { AgentText } from './AgentText'
import {
  nodeAt,
  nodeBadges,
  type Citation,
  type NodeAnnotations,
  type NodeStageNotes,
  type StageNote,
} from './model'

export interface ExplainTreeProps {
  story: Story
  /** The plan's head: the tree's symbols are code references there. */
  head: string | undefined
  /** The node Explain is on. */
  selected: number | undefined
  onSelect: (index: number) => void
  /** The review's annotations on each node (REF-3's kinds). */
  annotations: ReadonlyMap<number, NodeAnnotations>
  /** The agent's stage notes on each node, when there is an explanation. */
  notes: ReadonlyMap<number, NodeStageNotes>
  refs: readonly Citation[] | undefined
  /** The explanation no longer matches the PR: its notes are dimmed. */
  stale: boolean
}

function sameHosts(a: readonly HTMLElement[], b: readonly HTMLElement[]): boolean {
  return a.length === b.length && a.every((el, i) => el === b[i])
}

/** A graph note's words on the tree: its title, untrusted. */
function NoteLabel({ annotation, call }: { annotation: Annotation; call?: string }) {
  const spec = kindSpec(annotation.kind)
  return (
    <li className="explain-label" data-kind={annotation.kind} data-on={call ? 'call' : 'node'}>
      <Icon name={call ? 'arrow-right' : spec.icon} size={12} className="explain-label-icon" />
      {call && <span className="explain-label-call">{revealInvisible(call)}</span>}
      <span className="explain-label-text">{revealInvisible(annotation.title)}</span>
    </li>
  )
}

function StageLabel({
  note,
  refs,
  call,
}: {
  note: StageNote
  refs: readonly Citation[] | undefined
  call?: string
}) {
  return (
    <li className="explain-label explain-stage" data-on={call ? 'call' : 'node'}>
      {call && (
        <>
          <Icon name="arrow-right" size={12} className="explain-label-icon" />
          <span className="explain-label-call">{revealInvisible(call)}</span>
        </>
      )}
      <AgentText text={note.note} refs={refs} className="explain-label-text" />
    </li>
  )
}

/** What sits on one node of the tree: REF-3's badges, then the labels on the call into it and on the node itself. */
function NodeAside({
  parent,
  annotations,
  notes,
  refs,
  stale,
}: {
  parent: StoryNode | undefined
  annotations: NodeAnnotations | undefined
  notes: NodeStageNotes | undefined
  refs: readonly Citation[] | undefined
  stale: boolean
}) {
  const all = annotations ? [...annotations.here, ...annotations.onCall, ...annotations.calls] : []
  const badges = nodeBadges(all)
  const graphNotes = (list: readonly Annotation[] | undefined) =>
    (list ?? []).filter((a) => a.kind === 'graph-note')
  const into = parent?.symbol ? `${shortSymbol(parent.symbol)} calls it` : 'the call into it'
  const callee = (a: Annotation) => {
    const target = a.targets.find((t) => t.ref.callee)
    return target?.ref.callee ? `calls ${shortSymbol(target.ref.callee)}` : 'a call'
  }
  const labels: ReactNode[] = [
    ...(notes?.onCall ?? []).map((n, i) => (
      <StageLabel key={`sc${i}`} note={n} refs={refs} call={into} />
    )),
    ...graphNotes(annotations?.onCall).map((a) => (
      <NoteLabel key={a.id} annotation={a} call={into} />
    )),
    ...(notes?.here ?? []).map((n, i) => <StageLabel key={`sh${i}`} note={n} refs={refs} />),
    ...graphNotes(annotations?.here).map((a) => <NoteLabel key={a.id} annotation={a} />),
    ...(notes?.calls ?? []).map((n, i) => (
      <StageLabel
        key={`sx${i}`}
        note={n}
        refs={refs}
        call={`calls ${shortSymbol(n.edge?.callee ?? '')}`}
      />
    )),
    ...graphNotes(annotations?.calls).map((a) => (
      <NoteLabel key={a.id} annotation={a} call={callee(a)} />
    )),
  ]
  if (badges.length === 0 && labels.length === 0) return null
  return (
    <div className="explain-aside" data-stale={stale || undefined}>
      <TreeBadges counts={badges} />
      {labels.length > 0 && <ul className="explain-labels">{labels}</ul>}
    </div>
  )
}

/**
 * A story's call tree in Explain (§7): UI-8's `CallTree` as it is, so the tree reads the same as in the Plan panel,
 * with what Explain adds on each row: REF-3's badges for the review's annotations, graph notes and the agent's stage
 * notes as labels on the node, or on the call into it when the note names that call. A click or Enter on a row selects
 * its node: the diff and the map follow it.
 *
 * `CallTree` has no slot for this yet, so the labels are portals into its rows, matched by position with
 * `treeRows`. When the rows do not match (CallTree changed its markup), the labels are listed under the tree instead,
 * never lost.
 */
export function ExplainTree({
  story,
  head,
  selected,
  onSelect,
  annotations,
  notes,
  refs,
  stale,
}: ExplainTreeProps) {
  const box = useRef<HTMLDivElement>(null)
  const rows = treeRows(story)
  const [hosts, setHosts] = useState<HTMLElement[]>([])
  useLayoutEffect(() => {
    const found = [
      ...(box.current?.querySelectorAll<HTMLElement>('.plan-tree > li.plan-tree-row') ?? []),
    ]
    setHosts((was) => (sameHosts(was, found) ? was : found))
    // The node Explain is on, whether or not it has a symbol CallTree can mark
    found.forEach((el, i) => {
      const current = rows[i]?.node.index === selected
      if (current) el.setAttribute('aria-current', 'step')
      else el.removeAttribute('aria-current')
    })
  })
  const matched = hosts.length === rows.length
  const rowOf = (target: EventTarget | null) => {
    const li = target instanceof Element ? target.closest('li.plan-tree-row') : null
    const at = li ? hosts.indexOf(li as HTMLElement) : -1
    return at >= 0 ? rows[at]?.node : undefined
  }
  const onClick = (event: MouseEvent) => {
    // A code reference and the row's button act themselves (and select through the resolver and `onSymbol`)
    if (event.target instanceof Element && event.target.closest('a[href], button')) return
    const node = rowOf(event.target)
    if (node) onSelect(node.index)
  }
  const onKeyDown = (event: KeyboardEvent) => {
    if (event.key !== 'Enter') return
    if (event.target instanceof Element && event.target.closest('a[href], button')) return
    const node = rowOf(event.target)
    if (!node) return
    event.preventDefault()
    onSelect(node.index)
  }
  const selectedNode = nodeAt(story, selected)
  const aside = (node: StoryNode) => (
    <NodeAside
      parent={nodeAt(story, node.parent)}
      annotations={annotations.get(node.index)}
      notes={notes.get(node.index)}
      refs={refs}
      stale={stale}
    />
  )
  return (
    // The rows inside are links, buttons and focusable nodes: the box only routes their clicks and keys
    <div
      ref={box}
      className="explain-tree"
      data-story={story.id}
      onClick={onClick}
      onKeyDown={onKeyDown}
    >
      <CallTree
        story={story}
        selectedSymbol={selectedNode?.symbol}
        onSymbol={(symbol) => {
          const node = story.tree.find((n) => n.symbol === symbol)
          if (node) onSelect(node.index)
        }}
        {...(head ? { head } : {})}
        showOverlay={story.source === 'BOTH'}
      />
      {matched
        ? rows.map(({ node }, i) => createPortal(aside(node), hosts[i], `aside-${node.index}`))
        : hosts.length > 0 && (
            <ul className="explain-tree-fallback" aria-label="Notes on the tree">
              {rows.map(({ node }) => (
                <li key={node.index}>
                  <span className="explain-label-call">{revealInvisible(node.label)}</span>
                  {aside(node)}
                </li>
              ))}
            </ul>
          )}
    </div>
  )
}
