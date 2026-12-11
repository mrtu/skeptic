import { useState } from 'react'
import { Badge, EmptyState, Icon, SkepticMark, Tooltip } from '../../ui'
import { entryKindLabel } from '../code/symbols'
import { revealBidi } from '../review/markdown'
import { CallTree } from './CallTree'
import { fileName, formatRisk, storyIntent, type Hint, type Story } from './model'

const KIND_WORDS: Record<Story['kind'], string> = {
  ENTRY_POINT: 'Entry point',
  CROSS_CUTTING: 'Cross-cutting',
  NOT_ON_PATH: 'Not on a path',
}

const SOURCE_WORDS: Record<Story['source'], string> = {
  INDEX: 'From the index',
  OVERLAY: 'From an overlay flow',
  BOTH: 'From an overlay flow and the index',
}

/** The first line of a hint, as plain text for a subtitle. */
function firstLine(text: string): string {
  return (
    text
      .split('\n')
      .map((l) => l.trim())
      .find((l) => l !== '') ?? ''
  )
}

export interface StoryListProps {
  stories: readonly Story[]
  hints: readonly Hint[]
  selectedUnit?: string
  selectedSymbol?: string
  onUnit: (unit: string) => void
  onSymbol: (symbol: string, unit: string | undefined) => void
  /** The plan's head, which the call trees' symbols are at. */
  head?: string
}

/**
 * The stories (explain-mode.md §5): the plan's units in reading order, one per entry point reached, one per
 * cross-cutting symbol, then what is on no path. Named by the entry point, the agent's intent hint as a subtitle,
 * marked as the agent's. Each opens to its call tree.
 */
export function StoryList({
  stories,
  hints,
  selectedUnit,
  selectedSymbol,
  onUnit,
  onSymbol,
  head,
}: StoryListProps) {
  const [open, setOpen] = useState<ReadonlySet<string>>(() => new Set())
  if (stories.length === 0) {
    return (
      <EmptyState title="No stories" icon="workflow" compact>
        This plan has no stories: it was made before stories existed, or the PR changes nothing
        analysed.
      </EmptyState>
    )
  }
  const toggle = (id: string) =>
    setOpen((was) => {
      const next = new Set(was)
      if (next.has(id)) next.delete(id)
      else next.add(id)
      return next
    })
  return (
    <ol className="plan-units" aria-label="Stories">
      {stories.map((story) => {
        const expanded = open.has(story.id)
        const intent = storyIntent(story, hints)
        const body = `plan-story-${story.id}`
        const selected = selectedUnit !== undefined && story.units.includes(selectedUnit)
        return (
          <li
            key={story.id}
            className="plan-unit plan-story"
            data-selected={selected || undefined}
            data-story={story.id}
          >
            <div className="plan-unit-head">
              <Tooltip content={story.title}>
                <button
                  type="button"
                  className="plan-unit-toggle"
                  aria-expanded={expanded}
                  aria-controls={body}
                  onClick={() => toggle(story.id)}
                >
                  <Icon name={expanded ? 'chevron-down' : 'chevron-right'} size={12} />
                  <span className="plan-unit-pos">{story.position}</span>
                  <span className="plan-unit-title">{revealBidi(story.title)}</span>
                </button>
              </Tooltip>
              <Tooltip content={`Risk ${formatRisk(story.risk)}: the highest among its units`}>
                <span
                  className="plan-risk"
                  tabIndex={0}
                  aria-label={`Risk ${formatRisk(story.risk)}`}
                >
                  {formatRisk(story.risk)}
                </span>
              </Tooltip>
            </div>
            {intent && (
              <p className="plan-story-intent">
                <SkepticMark size={12} />
                <span className="plan-story-intent-text">{revealBidi(firstLine(intent.text))}</span>
              </p>
            )}
            <div className="plan-unit-chips">
              <span className="plan-meta">
                {story.entryPoint ? entryKindLabel(story.entryPoint.kind) : KIND_WORDS[story.kind]}
              </span>
              {!story.traced && (
                <Badge
                  tone="neutral"
                  glyph="circle-slash"
                  tooltip="Not traced: this code has no call graph yet (DESIGN §9.7)"
                >
                  not traced
                </Badge>
              )}
              {story.source !== 'INDEX' && (
                <span className="plan-chip">{SOURCE_WORDS[story.source]}</span>
              )}
              {story.units.map((u) => (
                <Tooltip key={u} content={`Show unit ${u} in the units view`}>
                  <button
                    type="button"
                    className="plan-unit-ref"
                    aria-pressed={u === selectedUnit}
                    onClick={() => onUnit(u)}
                  >
                    {u}
                  </button>
                </Tooltip>
              ))}
            </div>
            {expanded && (
              <div className="plan-unit-body" id={body}>
                <p className="plan-meta">{SOURCE_WORDS[story.source]}</p>
                <CallTree
                  story={story}
                  selectedSymbol={selectedSymbol}
                  onSymbol={onSymbol}
                  {...(head ? { head } : {})}
                  showOverlay={story.source === 'BOTH'}
                />
                {(story.files ?? []).length > 0 && (
                  <ul className="plan-list" aria-label="Files">
                    {story.files!.map((p) => (
                      <li key={p} title={p}>
                        {revealBidi(fileName(p))}
                      </li>
                    ))}
                  </ul>
                )}
                {(story.notes ?? []).length > 0 && (
                  <ul className="plan-list plan-notes" aria-label="Notes">
                    {story.notes!.map((n, i) => (
                      <li key={i}>{revealBidi(n)}</li>
                    ))}
                  </ul>
                )}
              </div>
            )}
          </li>
        )
      })}
    </ol>
  )
}
