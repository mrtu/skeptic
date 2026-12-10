import { Icon, IconButton, Tooltip } from '../../../ui'
import { revealBidi } from '../../review/markdown'
import { fileName } from '../location'
import { trail as appTrail, useTrail, type Trail, type TrailEntry } from '../trail'

export interface TrailBarProps {
  /** Takes the user to an entry the trail has already moved to. */
  onGo(entry: TrailEntry): void
  store?: Trail
}

/** Back and forward on the trail of navigations, and the trail itself as one line of places (DESIGN §11.2). */
export function TrailBar({ onGo, store = appTrail }: TrailBarProps) {
  const { entries, index } = useTrail(store)
  const go = (entry: TrailEntry | undefined) => entry && onGo(entry)
  return (
    <nav className="code-trail" aria-label="Trail">
      <div className="code-trail-buttons">
        <IconButton
          size="sm"
          icon="arrow-left"
          label="Back"
          disabled={index <= 0}
          onClick={() => go(store.back())}
        />
        <IconButton
          size="sm"
          icon="arrow-right"
          label="Forward"
          disabled={index >= entries.length - 1}
          onClick={() => go(store.forward())}
        />
        <span className="code-trail-title">Trail</span>
      </div>
      {entries.length === 0 ? (
        <span className="code-trail-empty">Places you go to with F12 or a link appear here</span>
      ) : (
        <ol className="code-trail-list">
          {entries.map((entry, i) => {
            const where = `${entry.pr !== undefined ? `PR #${entry.pr} ` : ''}${revealBidi(entry.path)}${entry.line ? `:${entry.line}` : ''}`
            return (
              <li key={i}>
                {i > 0 && <Icon name="chevron-right" size={12} className="code-trail-sep" />}
                <Tooltip content={where}>
                  <button
                    type="button"
                    aria-current={i === index ? 'location' : undefined}
                    onClick={() => go(store.goTo(i))}
                  >
                    {entry.pr !== undefined ? (
                      <span className="code-trail-label">PR #{entry.pr}</span>
                    ) : entry.label ? (
                      <span className="code-trail-label">{revealBidi(entry.label)}</span>
                    ) : null}
                    <span className="code-trail-where">
                      {revealBidi(fileName(entry.path))}
                      {entry.line ? `:${entry.line}` : ''}
                    </span>
                  </button>
                </Tooltip>
              </li>
            )
          })}
        </ol>
      )}
    </nav>
  )
}
