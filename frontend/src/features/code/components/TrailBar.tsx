import { fileName } from '../location'
import { trail as appTrail, useTrail, type Trail, type TrailEntry } from '../trail'

export interface TrailBarProps {
  /** Takes the user to an entry the trail has already moved to. */
  onGo(entry: TrailEntry): void
  store?: Trail
}

/** Back and forward on the trail of navigations, and the trail itself (DESIGN §11.2). */
export function TrailBar({ onGo, store = appTrail }: TrailBarProps) {
  const { entries, index } = useTrail(store)
  const go = (entry: TrailEntry | undefined) => entry && onGo(entry)
  return (
    <nav className="code-trail" aria-label="Trail">
      <div className="code-trail-buttons">
        <button
          type="button"
          aria-label="Back"
          title="Back (⌃-)"
          disabled={index <= 0}
          onClick={() => go(store.back())}
        >
          ◂
        </button>
        <button
          type="button"
          aria-label="Forward"
          title="Forward (⌃⇧-)"
          disabled={index >= entries.length - 1}
          onClick={() => go(store.forward())}
        >
          ▸
        </button>
        <span className="code-trail-title">Trail</span>
      </div>
      {entries.length > 0 && (
        <ol className="code-trail-list">
          {entries.map((entry, i) => (
            <li key={i}>
              <button
                type="button"
                aria-current={i === index ? 'location' : undefined}
                title={`${entry.pr !== undefined ? `PR #${entry.pr} ` : ''}${entry.path}${entry.line ? `:${entry.line}` : ''}`}
                onClick={() => go(store.goTo(i))}
              >
                {entry.pr !== undefined ? (
                  <span className="code-trail-label">PR #{entry.pr}</span>
                ) : entry.label ? (
                  <span className="code-trail-label">{entry.label}</span>
                ) : null}
                <span className="code-trail-where">
                  {fileName(entry.path)}
                  {entry.line ? `:${entry.line}` : ''}
                </span>
              </button>
            </li>
          ))}
        </ol>
      )}
    </nav>
  )
}
