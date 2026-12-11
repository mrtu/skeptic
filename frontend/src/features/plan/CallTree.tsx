import type { CSSProperties } from 'react'
import { Icon, IconButton, Tooltip, type IconName } from '../../ui'
import { buildCodeRef, CodeRefLink } from '../refs'
import { shortSymbol } from '../code/symbols'
import { revealBidi } from '../review/markdown'
import { treeRows, type Story, type StoryNode } from './model'

const KIND_ICON: Record<StoryNode['kind'], IconName> = {
  ENTRY_POINT: 'play',
  CALL: 'code',
  FOLDED: 'kebab',
  CROSS_CUTTING: 'iterations',
  FILES: 'file',
}

const EDGE_WORDS: Record<NonNullable<StoryNode['edge']>, string> = {
  RESOLVED: 'Called here, resolved by the compiler',
  BY_NAME: 'Called here, matched by name only',
  OVERLAY: 'Called here, from an overlay flow',
}

/** What a node's tooltip says: its full id, how sure its edge is, what it stands for. Text only. */
function describe(node: StoryNode, withId = true): string {
  const parts: string[] = []
  if (node.symbol && withId) parts.push(node.symbol)
  if (node.kind === 'FOLDED' && node.folded?.length) {
    parts.push(`Unchanged calls: ${node.folded.map(shortSymbol).join(' → ')}`)
  }
  if (node.kind === 'CROSS_CUTTING') {
    parts.push(
      node.wraps !== undefined
        ? `Cross-cutting: it wraps ${node.wraps} entry points`
        : 'Cross-cutting: it wraps many entry points',
    )
  }
  if (node.edge) parts.push(EDGE_WORDS[node.edge])
  if (node.via) parts.push(`Via ${node.via}`)
  return parts.join('\n') || node.label
}

export interface CallTreeProps {
  story: Story
  /** The symbol selected elsewhere (the Flow view, the diff): its node is marked. */
  selectedSymbol?: string
  /** "Show in the Flow view" on a node with a symbol. */
  onSymbol?: (symbol: string, unit: string | undefined) => void
  /** The plan's head: a node with a symbol is a code reference there, opening its declaration (REF-2). */
  head?: string
  /** Overlay coverage marks, for a story whose tree merges overlay and index paths. */
  showOverlay?: boolean
}

/**
 * A story's call tree (explain-mode.md §7), indented like an IDE's call hierarchy: the entry point at the root, the
 * calls down to each changed symbol, changed nodes marked by change kind, unchanged runs folded, cross-cutting
 * wrappers as one node, and by-name or overlay edges dashed. Labels and ids are untrusted text.
 */
export function CallTree({ story, selectedSymbol, onSymbol, showOverlay, head }: CallTreeProps) {
  const rows = treeRows(story)
  return (
    <ol className="plan-tree" aria-label={`Call tree of ${story.title}`}>
      {rows.map(({ node, depth }) => {
        const style = { '--plan-depth': depth } as CSSProperties
        const content = (
          <>
            <span
              className="plan-tree-edge"
              data-edge={node.edge && node.edge !== 'RESOLVED' ? 'dashed' : undefined}
              aria-hidden="true"
            />
            <Icon name={KIND_ICON[node.kind]} size={12} />
            <span className="plan-tree-label">{revealBidi(node.label)}</span>
            {node.kind === 'CROSS_CUTTING' && node.wraps !== undefined && (
              <span className="plan-chip">wraps {node.wraps}</span>
            )}
            {node.changed && (node.changeKinds ?? []).length > 0 && (
              <span className="plan-change-kinds">
                {node.changeKinds!.map((k) => k.toLowerCase()).join(', ')}
              </span>
            )}
            {showOverlay && node.overlay === false && (
              <span className="plan-chip">not in the overlay</span>
            )}
            {node.unit && <span className="plan-tree-unit">{node.unit}</span>}
          </>
        )
        const symbol = node.symbol
        // A story node is about its own symbol: the declaration opens, wherever the call to it is
        const ref =
          symbol && head ? buildCodeRef({ commit: head, side: 'HEAD', symbol }) : undefined
        return (
          <li
            key={node.index}
            className="plan-tree-row"
            style={style}
            data-changed={node.changed || undefined}
            data-kind={node.kind}
            data-selected={(symbol !== undefined && symbol === selectedSymbol) || undefined}
          >
            {ref ? (
              <CodeRefLink
                codeRef={ref}
                what={describe(node, false) || node.label}
                className="plan-tree-node"
              >
                {content}
              </CodeRefLink>
            ) : (
              <Tooltip content={describe(node)}>
                <span className="plan-tree-node" tabIndex={0}>
                  {content}
                </span>
              </Tooltip>
            )}
            {symbol && onSymbol && (
              <IconButton
                size="sm"
                variant="invisible"
                icon="workflow"
                className="plan-tree-flow"
                label={`Show ${shortSymbol(symbol)} in the Flow view`}
                aria-pressed={symbol === selectedSymbol}
                onClick={() => onSymbol(symbol, node.unit)}
              />
            )}
          </li>
        )
      })}
    </ol>
  )
}
