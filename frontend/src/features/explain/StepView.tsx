import { Button, Icon, Kbd } from '../../ui'
import { kindSpec } from '../annotations/registry'
import { compareAnnotations } from '../annotations/place'
import type { Annotation } from '../annotations/types'
import { shortSymbol } from '../code/symbols'
import { useFileDiff } from '../diff/api'
import type { Story, StoryNode } from '../plan/model'
import { buildCodeRef } from '../refs/codeRef'
import { CodeRefLink } from '../refs/CodeRefLink'
import { revealInvisible } from '../review/markdown/text'
import { AgentText } from './AgentText'
import {
  hunksAt,
  type Citation,
  type Crumb,
  type DiffLine,
  type Located,
  type NodeAnnotations,
  type NodeStageNotes,
} from './model'

export interface StepViewProps {
  pr: number
  /** The plan's head: the code the step is at. */
  head: string | undefined
  story: Story
  node: StoryNode
  located: Located | undefined
  /** Where the node is among the story's stops, when it is one. */
  step: { at: number; of: number } | undefined
  crumbs: readonly Crumb[]
  onSelect: (index: number) => void
  onStep: (by: 1 | -1) => void
  canStep: { back: boolean; forward: boolean }
  /** Puts the centre pane on the step: the diff's hunks, or the head code. */
  onOpen: () => void
  annotations: NodeAnnotations | undefined
  notes: NodeStageNotes | undefined
  refs: readonly Citation[] | undefined
  stale: boolean
}

const MARK: Record<DiffLine['kind'], string> = { ADDED: '+', REMOVED: '-', CONTEXT: ' ' }

/** The hunks at a step, as text: a short excerpt of the diff, the whole of it a click away. */
function Change({
  pr,
  head,
  located,
}: {
  pr: number
  head: string | undefined
  located: Located | undefined
}) {
  const diff = useFileDiff(pr, head, located?.path ?? '', located !== undefined)
  if (!located) return <p className="explain-meta">The plan does not say where this code is.</p>
  if (diff.isPending) return <p className="explain-meta">Loading the change...</p>
  if (diff.isError) {
    return (
      <p className="explain-meta">
        This file is not changed in the PR, or its diff could not be loaded.
      </p>
    )
  }
  const { lines, cut } = hunksAt(diff.data, located)
  if (lines.length === 0) {
    return <p className="explain-meta">No change inside this symbol: it is on the path only.</p>
  }
  return (
    <>
      <table className="explain-hunk" aria-label={`Change in ${located.path}`}>
        <colgroup>
          <col className="explain-hunk-col-ln" />
          <col className="explain-hunk-col-mark" />
          <col />
        </colgroup>
        <tbody>
          {lines.map((line, i) => (
            <tr key={i} className={`explain-hunk-line ${line.kind.toLowerCase()}`}>
              <td className="explain-hunk-ln">
                {line.kind === 'REMOVED' ? line.baseLine : line.headLine}
              </td>
              <td className="explain-hunk-mark">{MARK[line.kind]}</td>
              <td className="explain-hunk-code">{revealInvisible(line.text)}</td>
            </tr>
          ))}
        </tbody>
      </table>
      {cut && <p className="explain-meta">More in the diff.</p>}
    </>
  )
}

/** A NOT_ON_PATH story's files: each a reference that opens its diff. */
function Files({ story, head }: { story: Story; head: string | undefined }) {
  return (
    <ul className="explain-files" aria-label="Files">
      {(story.files ?? []).map((path) => (
        <li key={path}>
          <CodeRefLink
            codeRef={head ? buildCodeRef({ commit: head, side: 'HEAD', path }) : undefined}
            full
          >
            {revealInvisible(path)}
          </CodeRefLink>
        </li>
      ))}
    </ul>
  )
}

/** What the review says at the step: the agent's stage notes, then REF-3's rows by kind, findings by severity. */
function ReviewSays({
  annotations,
  notes,
  refs,
  stale,
  parent,
}: {
  annotations: NodeAnnotations | undefined
  notes: NodeStageNotes | undefined
  refs: readonly Citation[] | undefined
  stale: boolean
  parent: string | undefined
}) {
  const stage = kindSpec('stage-note')
  const rows: { annotation: Annotation; where?: string }[] = [
    ...(annotations?.onCall ?? []).map((a) => ({ annotation: a, where: 'On the call into it' })),
    ...(annotations?.here ?? []).map((a) => ({ annotation: a })),
    ...(annotations?.calls ?? []).map((a) => ({ annotation: a, where: 'On a call it makes' })),
  ].sort((a, b) => compareAnnotations(a.annotation, b.annotation))
  const stageNotes = [
    ...(notes?.onCall ?? []).map((n) => ({
      note: n,
      where: parent ? `On the call from ${shortSymbol(parent)}` : 'On the call into it',
    })),
    ...(notes?.here ?? []).map((n) => ({ note: n, where: undefined })),
    ...(notes?.calls ?? []).map((n) => ({
      note: n,
      where: `On its call to ${shortSymbol(n.edge?.callee ?? '')}`,
    })),
  ]
  if (rows.length === 0 && stageNotes.length === 0) {
    return <p className="explain-meta">The review says nothing at this step.</p>
  }
  return (
    <>
      {stageNotes.length > 0 && (
        <ul
          className="explain-stage-notes"
          aria-label="Stage notes"
          data-stale={stale || undefined}
        >
          {stageNotes.map(({ note, where }, i) => (
            <li key={i} className="explain-stage-note">
              <span className="explain-stage-kind">
                <Icon name={stage.icon} size={12} /> {stage.label}
                {where && ` · ${where}`}
              </span>
              <AgentText text={note.note} refs={refs} />
            </li>
          ))}
        </ul>
      )}
      {rows.length > 0 && (
        <ul className="ann-rows explain-rows" aria-label="Findings, hints and notes">
          {rows.map(({ annotation }) => {
            const spec = kindSpec(annotation.kind)
            const Row = spec.renderers.Row
            return <Row key={annotation.id} annotation={annotation} spec={spec} />
          })}
        </ul>
      )}
    </>
  )
}

/**
 * The step view (explain-mode §3, step 3): where the tour is, the change at this step beside what the review says
 * about it, and the buttons that step and open the diff.
 */
export function StepView({
  pr,
  head,
  story,
  node,
  located,
  step,
  crumbs,
  onSelect,
  onStep,
  canStep,
  onOpen,
  annotations,
  notes,
  refs,
  stale,
}: StepViewProps) {
  const parent = crumbs.length > 1 ? crumbs[crumbs.length - 2].node.symbol : undefined
  const kinds = (node.changeKinds ?? []).map((k) => k.toLowerCase()).join(', ')
  return (
    <section className="explain-step" aria-label="Step">
      <div className="explain-step-head explain-stepper">
        <span className="explain-step-pos">
          {step ? `Step ${step.at} of ${step.of}` : 'Not a stop'}
        </span>
        <code className="explain-step-symbol" title={node.symbol ?? node.label}>
          {revealInvisible(node.symbol ? shortSymbol(node.symbol) : node.label)}
        </code>
        {node.changed && kinds && <span className="explain-meta">changed: {kinds}</span>}
        <span className="explain-spacer" />
        <Button size="sm" icon="arrow-left" disabled={!canStep.back} onClick={() => onStep(-1)}>
          Previous
        </Button>
        <Button size="sm" disabled={!canStep.forward} onClick={() => onStep(1)}>
          Next <Icon name="arrow-right" size={12} />
        </Button>
      </div>
      <nav className="explain-crumbs" aria-label="Where the tour is">
        <ol>
          {crumbs.map((crumb) => (
            <li key={crumb.node.index}>
              <button
                type="button"
                className="explain-crumb"
                aria-current={crumb.node.index === node.index ? 'step' : undefined}
                onClick={() => onSelect(crumb.node.index)}
              >
                {revealInvisible(crumb.node.label)}
              </button>
              {crumb.branch && (
                <span className="explain-meta">
                  {' '}
                  branch {crumb.branch.at} of {crumb.branch.of}
                </span>
              )}
            </li>
          ))}
        </ol>
      </nav>
      <div className="explain-step-body">
        <div className="explain-change">
          <div className="explain-pane-head">
            <h4 className="explain-pane-title">Change at this step</h4>
            <span className="explain-spacer" />
            <Button size="sm" variant="invisible" icon="link-external" onClick={onOpen}>
              Open in diff <Kbd keys="enter" />
            </Button>
          </div>
          {node.kind === 'FILES' ? (
            <Files story={story} head={head} />
          ) : (
            <Change pr={pr} head={head} located={located} />
          )}
        </div>
        <div className="explain-says">
          <div className="explain-pane-head">
            <h4 className="explain-pane-title">What the review says</h4>
          </div>
          <ReviewSays
            annotations={annotations}
            notes={notes}
            refs={refs}
            stale={stale}
            parent={parent}
          />
        </div>
      </div>
    </section>
  )
}
