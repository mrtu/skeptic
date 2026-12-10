import type { ReactNode } from 'react'
import { Icon } from './Icon'
import { safeHttpsUrl } from './links'
import { Tooltip } from './Tooltip'

export interface ExternalLinkProps {
  /** Must be `https`. Anything else renders the children as plain text, with no link. */
  href: string
  children: ReactNode
  /** The external-link icon after the text, on by default. */
  icon?: boolean
  className?: string
  /** The tooltip, the full URL by default. */
  tooltip?: string
}

/**
 * A link that leaves the app (UX §6): `https` only, a new tab with `noopener noreferrer`, an external-link icon,
 * and the full URL in its tooltip. A read, so N2 holds.
 */
export function ExternalLink({
  href,
  children,
  icon = true,
  className,
  tooltip,
}: ExternalLinkProps) {
  const safe = safeHttpsUrl(href)
  if (!safe) {
    return <span className={className}>{children}</span>
  }
  return (
    <Tooltip content={tooltip ?? safe}>
      <a
        href={safe}
        target="_blank"
        rel="noopener noreferrer"
        className={['sk-external-link', className].filter(Boolean).join(' ')}
      >
        {children}
        {icon && <Icon name="link-external" size={12} className="sk-external-icon" />}
      </a>
    </Tooltip>
  )
}
