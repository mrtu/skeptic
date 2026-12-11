import { IconButton, Icon } from '../../ui'
import { STATE_LABEL } from './CodeRefLink'
import { refLabel } from './label'
import type { RefNoticeState } from './useWorkspaceRefResolver'
import './refs.css'

const WHERE: Record<RefNoticeState['destination']['kind'], string> = {
  diff: 'Shown in the diff.',
  file: 'Not changed in this PR: shown read-only at the head.',
  code: 'Opened in the code screen.',
  none: 'Nothing to open.',
}

/**
 * What the workspace says after opening a reference that needs saying (§2.4, Q3): where it was carried from ("moved
 * from :198 at a1b2c3d"), that it is stale or lost, why a symbol could not be opened, and for a file opened in the
 * centre pane, "Open in code screen" (Q2). The ref's label and the reason are text.
 */
export function RefNotice({
  notice,
  onDismiss,
  onOpenCode,
}: {
  notice: RefNoticeState
  onDismiss: () => void
  /** Opens the code screen at the ref's place, with the PR page on the trail. */
  onOpenCode: (href: string) => void
}) {
  const { resolution, destination } = notice
  const state = STATE_LABEL[resolution.state]
  const at = resolution.at ?? notice.ref
  return (
    <div className="ref-notice" role="status" data-state={resolution.state}>
      <Icon name={resolution.state === 'current' ? 'info' : 'alert'} size={12} />
      <code className="ref-link-label">{refLabel(at, { full: true })}</code>
      {state && (
        <span className="ref-link-state" data-state={resolution.state}>
          {state}
        </span>
      )}
      <span className="ref-notice-text">
        {resolution.reason ? `${resolution.reason}. ` : ''}
        {WHERE[destination.kind]}
      </span>
      <span className="ref-notice-spacer" />
      {notice.codeScreen && (
        <a
          className="ref-notice-open"
          href={notice.codeScreen}
          onClick={(event) => {
            if (event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey) return
            event.preventDefault()
            onOpenCode(notice.codeScreen!)
          }}
        >
          Open in code screen
        </a>
      )}
      <IconButton size="sm" icon="x" label="Dismiss" onClick={onDismiss} />
    </div>
  )
}
