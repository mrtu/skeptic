import ReactMarkdown from 'react-markdown'
import type { Components } from 'react-markdown'
import { remarkDropHtml } from './dropHtml'
import { REMARK_PLUGINS, remarkRevealInvisible } from './parse'
import { revealInvisible } from './text'

interface SafeMarkdownProps {
  children: string
  /**
   * Raw HTML in the text: `escape` (the default) shows it as text, as review files write `List<String>` outside
   * code. `drop` leaves tags and complete comments out and keeps the text between them, HTML blocks included, as
   * text nodes: for GitHub comments, whose bots write HTML comments and pictures GitHub itself would not show as
   * markup. A comment with no end says "[HTML comment not shown]". Never rendered as HTML.
   */
  html?: 'escape' | 'drop'
}

const LINK_PROTOCOLS = new Set(['http:', 'https:', 'mailto:'])
const DATA_IMAGE = /^data:image\/(png|jpeg|gif|webp);base64,[a-z0-9+/=\s]*$/i

/**
 * Parses a URL the way the browser will, so case tricks, leading whitespace and control characters
 * are normalised before any check. Returns the absolute URL, or undefined when it cannot be parsed.
 */
function parse(raw: string | undefined): URL | undefined {
  if (!raw) return undefined
  try {
    return new URL(raw, window.location.href)
  } catch {
    return undefined
  }
}

/** A link target that is safe to put in an href: http, https or mailto only, as an allow list. */
export function safeLinkHref(raw: string | undefined): string | undefined {
  const url = parse(raw)
  return url && LINK_PROTOCOLS.has(url.protocol) ? url.href : undefined
}

/** An image source that never causes a remote request: same-origin, or a raster data URI. */
export function safeImageSrc(raw: string | undefined): string | undefined {
  if (raw && DATA_IMAGE.test(raw.trim())) return raw.trim()
  const url = parse(raw)
  if (
    url &&
    (url.protocol === 'http:' || url.protocol === 'https:') &&
    url.origin === window.location.origin
  ) {
    return url.href
  }
  return undefined
}

/**
 * Markdown renderer for untrusted content (DESIGN §14).
 *
 * - No raw HTML: shown as text (react-markdown's default), or dropped with `html="drop"`.
 * - Links: http, https and mailto only. The shown URL is the parsed href, so it always matches the target.
 * - Images: same-origin or raster data URIs only. Anything else becomes a link, never a request.
 * - rel="noopener noreferrer" on every link.
 * - Bidi controls and every other invisible character are shown as visible markers, never applied. That runs on the
 *   parsed tree, so a character reference such as `&#x202E;` is caught too (`remarkRevealInvisible`, U10-2).
 */
export function SafeMarkdown({ children, html = 'escape' }: SafeMarkdownProps) {
  const components: Components = {
    a: ({ href, children }) => {
      const safe = safeLinkHref(href)
      if (!safe) {
        return <span>{children} [blocked link]</span>
      }
      return (
        <a href={safe} rel="noopener noreferrer" target="_blank">
          {children} [{safe}]
        </a>
      )
    },

    img: ({ src, alt }) => {
      const raw = typeof src === 'string' ? src : undefined
      const safe = safeImageSrc(raw)
      if (safe) {
        return <img src={safe} alt={alt ?? ''} />
      }
      const link = safeLinkHref(raw)
      return (
        <span>
          [remote image blocked
          {link ? (
            <>
              :{' '}
              <a href={link} rel="noopener noreferrer" target="_blank">
                {alt ? revealInvisible(alt) : link} [{link}]
              </a>
            </>
          ) : null}
          ]
        </span>
      )
    },
  }

  // Every URL is checked in the components above, which see the original value. The default transform
  // would drop data: images before they reach the img component.
  const urlTransform = (url: string) => url

  return (
    <div className="safe-markdown">
      <ReactMarkdown
        remarkPlugins={
          html === 'drop'
            ? [...REMARK_PLUGINS, remarkDropHtml, remarkRevealInvisible]
            : [...REMARK_PLUGINS, remarkRevealInvisible]
        }
        components={components}
        urlTransform={urlTransform}
      >
        {children}
      </ReactMarkdown>
    </div>
  )
}
