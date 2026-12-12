import { SkepticMark, type AgentDetail } from '../../ui'
import { CodeRefLink } from '../refs/CodeRefLink'
import { revealInvisible } from '../review/markdown/text'
import { splitCitations, type Citation } from './model'

/**
 * Text the agent wrote for the explanation (§7: untrusted, rendered as text): the Skeptic mark first, so it reads as
 * the agent's, then the text as text nodes with every invisible character shown, and each `[[n]]` citation Skeptic
 * resolved as a code reference (code-refs §5.2). Nothing in it is ever HTML or Markdown.
 */
export function AgentText({
  text,
  refs,
  detail,
  className,
  mark = true,
}: {
  text: string
  refs: readonly Citation[] | undefined
  detail?: AgentDetail
  className?: string
  /** The mark, unless a heading above already carries it. */
  mark?: boolean
}) {
  return (
    <span className={['explain-agent', className].filter(Boolean).join(' ')} data-origin="agent">
      {mark && <SkepticMark size={12} className="explain-agent-mark" detail={detail} />}
      <span className="explain-agent-text">
        {splitCitations(text, refs).map((segment, i) => {
          if (segment.kind === 'text') return <span key={i}>{revealInvisible(segment.text)}</span>
          if (segment.kind === 'dropped') {
            return (
              <span
                key={i}
                className="explain-ref-dropped"
                title={`Citation ${segment.n} did not resolve in the index, so Skeptic dropped it`}
              >
                (reference dropped)
              </span>
            )
          }
          return (
            <CodeRefLink
              key={i}
              codeRef={segment.ref}
              compact
              what={`Citation ${segment.n}`}
              className="explain-cite"
            />
          )
        })}
      </span>
    </span>
  )
}
