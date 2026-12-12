import { Badge, CountChips, SkepticMark, Tooltip, type SeverityCounts } from '../../ui'
import { entryKindLabel } from '../code/symbols'
import { formatRisk, storyIntent, type Hint, type Story } from '../plan/model'
import { revealInvisible } from '../review/markdown/text'

const KIND_WORDS: Record<Story['kind'], string> = {
  ENTRY_POINT: 'Entry point',
  CROSS_CUTTING: 'Cross-cutting',
  NOT_ON_PATH: 'Not on any path',
}

/** The first line of a hint, for a subtitle. Untrusted text. */
function firstLine(text: string): string {
  return (
    text
      .split('\n')
      .map((l) => l.trim())
      .find((l) => l !== '') ?? ''
  )
}

export interface ExplainStoriesProps {
  stories: readonly Story[]
  hints: readonly Hint[]
  selected: string | undefined
  onSelect: (id: string) => void
  /** Open findings per story, placed on its nodes and elsewhere on its files. */
  counts: ReadonlyMap<string, SeverityCounts>
}

/**
 * "What this PR does" (explain-mode §3, step 1, Q1, Q4): the plan's stories in reading order, each named by its entry
 * point with the agent's intent hint as a subtitle marked as the agent's, its open findings by severity and its risk.
 * What is on no path comes last, one story per layer, marked as not traced.
 */
export function ExplainStories({
  stories,
  hints,
  selected,
  onSelect,
  counts,
}: ExplainStoriesProps) {
  return (
    <ol className="explain-stories" aria-label="Stories">
      {stories.map((story) => {
        const intent = storyIntent(story, hints)
        const current = story.id === selected
        return (
          <li key={story.id} className="explain-story" data-story={story.id}>
            <button
              type="button"
              className="explain-story-button"
              aria-current={current ? 'true' : undefined}
              onClick={() => onSelect(story.id)}
            >
              <span className="explain-story-line">
                <span className="explain-story-pos">{story.position}</span>
                <span className="explain-story-title" title={story.title}>
                  {revealInvisible(story.title)}
                </span>
              </span>
              <span className="explain-story-line explain-meta">
                {story.entryPoint ? entryKindLabel(story.entryPoint.kind) : KIND_WORDS[story.kind]}
                {' · '}risk {formatRisk(story.risk)}
              </span>
            </button>
            <div className="explain-story-chips">
              <CountChips counts={counts.get(story.id) ?? {}} />
              {!story.traced && (
                <Badge
                  tone="neutral"
                  glyph="circle-slash"
                  tooltip="Not traced: this code has no call graph yet (DESIGN §9.7)"
                >
                  not traced
                </Badge>
              )}
            </div>
            {intent && (
              <Tooltip content="The agent's intent hint for this story">
                <p className="explain-story-intent" tabIndex={0} data-origin="agent">
                  <SkepticMark size={12} tooltip={false} />
                  <span>Intent (agent): {revealInvisible(firstLine(intent.text))}</span>
                </p>
              </Tooltip>
            )}
          </li>
        )
      })}
    </ol>
  )
}
