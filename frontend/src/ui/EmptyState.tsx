import type { ReactNode } from 'react'
import { Icon, type IconName } from './Icon'

export interface EmptyStateProps {
  /** What is empty, in a few words: "Not reviewed yet". */
  title: string
  /** Why, and what to do (UX §1.4): never a bare "Nothing here". */
  children?: ReactNode
  icon?: IconName
  /** A button or link that does the thing. */
  action?: ReactNode
  /** Smaller, for a pane rather than a page. */
  compact?: boolean
  className?: string
}

/** An empty list or pane that says why it is empty and what to do. */
export function EmptyState({
  title,
  children,
  icon,
  action,
  compact = false,
  className,
}: EmptyStateProps) {
  return (
    <div
      className={['sk-empty', compact ? 'sk-empty-compact' : undefined, className]
        .filter(Boolean)
        .join(' ')}
      role="status"
    >
      {icon && <Icon name={icon} size={compact ? 16 : 24} className="sk-empty-icon" />}
      <p className="sk-empty-title">{title}</p>
      {children && <div className="sk-empty-body">{children}</div>}
      {action && <div className="sk-empty-action">{action}</div>}
    </div>
  )
}
