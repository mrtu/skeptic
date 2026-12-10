import { ExternalLink } from './ExternalLink'
import { commitUrl } from './links'
import { formatAbsolute } from './RelativeTime'
import { Tooltip } from './Tooltip'

export interface ShaProps {
  sha: string
  /** `Meta.githubUrl`. With it, a full SHA links to its commit on GitHub (P10). */
  githubUrl?: string
  /** The commit date, added to the tooltip. */
  date?: string | Date
  className?: string
}

/** A commit SHA as 7 monospace characters, the full SHA (and date) in its tooltip (UX §1.2). */
export function Sha({ sha, githubUrl, date, className }: ShaProps) {
  const short = sha.slice(0, 7)
  const tooltip = date ? `${sha} · ${formatAbsolute(date)}` : sha
  const classes = ['sk-sha', className].filter(Boolean).join(' ')
  const href = commitUrl(githubUrl, sha)
  if (href) {
    return (
      <ExternalLink href={href} tooltip={tooltip} className={classes}>
        <code>{short}</code>
      </ExternalLink>
    )
  }
  return (
    <Tooltip content={tooltip}>
      <code className={classes} tabIndex={0} aria-label={`Commit ${sha}`}>
        {short}
      </code>
    </Tooltip>
  )
}
