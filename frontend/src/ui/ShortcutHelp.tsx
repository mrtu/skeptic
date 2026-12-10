import { Dialog } from './Dialog'
import { Kbd } from './Kbd'
import { GLOBAL_SCOPE, useShortcutList, type ShortcutEntry } from './shortcuts'

const SCOPE_TITLES: Record<string, string> = {
  [GLOBAL_SCOPE]: 'Everywhere',
}

function scopeTitle(scope: string): string {
  return SCOPE_TITLES[scope] ?? scope[0].toUpperCase() + scope.slice(1)
}

/** The `?` dialog: every shortcut registered right now, by scope (UX §1.7). */
export function ShortcutHelp({ open, onClose }: { open: boolean; onClose: () => void }) {
  const entries = useShortcutList()
  const scopes = new Map<string, ShortcutEntry[]>()
  for (const entry of entries) {
    scopes.set(entry.scope, [...(scopes.get(entry.scope) ?? []), entry])
  }
  return (
    <Dialog open={open} onClose={onClose} title="Keyboard shortcuts" width="sm">
      {[...scopes].map(([scope, list]) => (
        <section key={scope} className="sk-shortcut-scope" aria-label={scopeTitle(scope)}>
          <h3 className="sk-shortcut-scope-title">{scopeTitle(scope)}</h3>
          <dl className="sk-shortcut-list">
            {list.map((entry) => (
              <div key={entry.keys} className="sk-shortcut-row">
                <dt>
                  <Kbd keys={entry.keys} />
                </dt>
                <dd>{entry.description}</dd>
              </div>
            ))}
          </dl>
        </section>
      ))}
      <p className="sk-shortcut-note">
        Shortcuts do not apply while typing in a field or an editor, except Escape. In the diff and
        code editors, F12 and its variants navigate code.
      </p>
    </Dialog>
  )
}
