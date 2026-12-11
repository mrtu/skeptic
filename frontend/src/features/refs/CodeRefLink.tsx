import { useState, type MouseEvent, type ReactNode } from 'react'
import { Icon, Tooltip } from '../../ui'
import type { CodeRef } from './codeRef'
import { refCommit, refLabel, refPlace } from './label'
import type { RefState, Resolution } from './resolve'
import { useCodeRefResolver, useDeclaration } from './resolver'
import './refs.css'

/** The word a ref's state shows beside its label. Current refs show none. */
export const STATE_LABEL: Partial<Record<RefState, string>> = {
  moved: 'moved',
  changed: 'code changed',
  stale: 'stale',
  lost: 'lost',
}

export interface CodeRefLinkProps {
  /** The reference. Undefined (fields that make no ref) renders the content as plain text. */
  codeRef: CodeRef | undefined
  /** The full path in the label, not only the file name. */
  full?: boolean
  /** No icon: inline in a sentence or a dense row. */
  compact?: boolean
  /** A zone of the diff to land on, when the ref's lines are a zone's (a finding's anchor, a hint, a thread). */
  zone?: string
  /** Content in place of the label (a row). The label still names the link to assistive technology. */
  children?: ReactNode
  className?: string
  /** What the reference is, before its place, in the tooltip and the accessible name ("Flow step 2"). */
  what?: string
}

function tooltipOf(ref: CodeRef, resolution: Resolution, what?: string): string {
  const at = resolution.at ?? ref
  const lines = [what, refPlace(at), refCommit(at), resolution.reason].filter(
    (l): l is string => !!l,
  )
  if (resolution.state === 'symbol') lines.push('Looks the declaration up when opened')
  return lines.join('\n')
}

/**
 * Every rendered code reference (§2.5): a real link with the ref in its `href` (`?ref=` in a workspace), so a
 * middle-click opens a new tab and a copied link reopens the same place. A plain click asks the resolver: a changed
 * file reveals its lines in the diff, an unchanged one opens in the centre pane, a symbol opens its declaration.
 * ⌘-click (Ctrl-click) opens the code screen in a new tab (Q2). A carried ref says "moved", one made at another commit
 * "stale", one gone at the head "lost". A ref that cannot be opened is text with the reason, never a dead button.
 *
 * The label comes from one formatter, every invisible character shown as a marker: paths and symbols are untrusted.
 */
export function CodeRefLink({
  codeRef,
  full,
  compact,
  zone,
  children,
  className,
  what,
}: CodeRefLinkProps) {
  const resolver = useCodeRefResolver()
  const [touched, setTouched] = useState(false)
  // A symbol-only ref's declaration, looked up on the first hover, focus or click (or at once outside a workspace)
  useDeclaration(codeRef, touched || resolver.eager)
  if (!codeRef) return <span className={className}>{children}</span>

  const resolution = resolver.resolve(codeRef)
  const label = refLabel(codeRef, full ? { full } : {})
  const tip = tooltipOf(codeRef, resolution, what)
  const state = STATE_LABEL[resolution.state]
  const href = resolver.href(codeRef, resolution)
  const classes = ['ref-link', className].filter(Boolean).join(' ')
  const content = (
    <>
      {!compact && !children && (
        <Icon name={codeRef.path ? 'file' : 'code'} size={12} className="ref-link-icon" />
      )}
      {children ?? <code className="ref-link-label">{label}</code>}
      {state && (
        <span className="ref-link-state" data-state={resolution.state}>
          {state}
        </span>
      )}
    </>
  )
  const name = `${what ? `${what}: ` : ''}${label}${state ? ` (${state})` : ''}`

  if (resolution.state === 'unresolved' || href === undefined) {
    // Nothing to open: text with the reason, reachable by keyboard for its tooltip
    return (
      <Tooltip content={tip}>
        <span
          className={`${classes} ref-link-off`}
          data-state={resolution.state}
          tabIndex={0}
          aria-label={`${name}, ${resolution.reason ?? 'looking up its declaration'}`}
        >
          {content}
        </span>
      </Tooltip>
    )
  }

  const onClick = (event: MouseEvent<HTMLAnchorElement>) => {
    setTouched(true)
    if (event.button !== 0 || event.shiftKey || event.altKey) return
    event.preventDefault()
    void resolver.open(codeRef, {
      ...(event.metaKey || event.ctrlKey ? { codeScreen: true } : {}),
      ...(zone ? { zone } : {}),
    })
  }
  return (
    <Tooltip content={tip}>
      <a
        href={href}
        className={classes}
        data-state={resolution.state}
        data-ref-anchoring={codeRef.path ? 'path' : 'symbol'}
        aria-label={name}
        onClick={onClick}
        onPointerEnter={() => setTouched(true)}
        onFocus={() => setTouched(true)}
      >
        {content}
      </a>
    </Tooltip>
  )
}
