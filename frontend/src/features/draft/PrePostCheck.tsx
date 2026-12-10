import { Button, Icon, type IconName } from '../../ui'
import { revealInvisible } from '../review/markdown'
import {
  checkText,
  describeInvisible,
  needsLook,
  RULE_LABELS,
  type CheckFix,
  type CheckItem,
  type CheckLevel,
} from './check'

/** One text the check reads: the summary or a line comment. */
export interface CheckedPart {
  id: string
  /** "Summary" or `path:line`. */
  name: string
  text: string
}

export interface PartResult extends CheckedPart {
  items: CheckItem[]
}

export function checkParts(parts: readonly CheckedPart[]): PartResult[] {
  return parts.map((part) => ({ ...part, items: checkText(part.text) }))
}

export function lookCount(results: readonly PartResult[]): number {
  return results.reduce((n, r) => n + needsLook(r.items).length, 0)
}

export function dangerCount(results: readonly PartResult[]): number {
  return results.reduce((n, r) => n + r.items.filter((i) => i.level === 'danger').length, 0)
}

const LEVEL_ICONS: Record<CheckLevel, IconName> = {
  danger: 'alert',
  warning: 'alert',
  info: 'link-external',
}

const SHOWN = 160

/** The span as the user should see it: invisible characters named, every other invisible character shown, long spans cut. */
function shown(item: CheckItem): string {
  if (item.rule === 'invisible') return describeInvisible(item.decoded ?? item.text)
  const text = revealInvisible(item.text)
  return text.length > SHOWN ? `${text.slice(0, SHOWN)}…` : text
}

export interface PrePostCheckProps {
  results: readonly PartResult[]
  /** Applies a fix to a part's text. Absent: the check is read-only. */
  onFix?: (part: string, item: CheckItem, fix: CheckFix) => void
}

/**
 * The pre-post check (UX §5), shown before copying: per part, every raw HTML tag and comment, mention, link with its
 * full target, image and invisible character, with the mechanical fixes. Every value is a text node.
 */
export function PrePostCheck({ results, onFix }: PrePostCheckProps) {
  const flagged = results.filter((r) => r.items.length > 0)
  const looks = lookCount(results)
  if (flagged.length === 0) {
    return (
      <p className="pp-clean" role="status">
        <Icon name="check-circle" size={16} />
        Nothing to look at: no HTML, mentions, links, images or invisible characters.
      </p>
    )
  }
  return (
    <div className="pp-check">
      <p className="pp-summary" role="status">
        {looks > 0
          ? `${looks} ${looks === 1 ? 'thing' : 'things'} to look at before posting.`
          : 'Nothing risky. The links are listed with their full targets.'}{' '}
        GitHub shows what the preview hides: check each one is meant.
      </p>
      {flagged.map((part) => (
        <section key={part.id} className="pp-part" aria-label={`Check: ${part.name}`}>
          <h4 className="pp-part-name">{revealInvisible(part.name)}</h4>
          <ul className="pp-items">
            {part.items.map((item) => (
              <li
                key={`${item.rule}:${item.from}:${item.to}`}
                className={`pp-item pp-${item.level}`}
                data-rule={item.rule}
              >
                <Icon name={LEVEL_ICONS[item.level]} size={14} className="pp-icon" />
                <div className="pp-body">
                  <div className="pp-head">
                    <span className="pp-rule">{RULE_LABELS[item.rule]}</span>
                    <code className="pp-text">{shown(item)}</code>
                  </div>
                  <p className="pp-detail">{item.detail}</p>
                  {item.target !== undefined && (
                    <p className="pp-target">
                      <span className="sk-visually-hidden">Target: </span>
                      <code>{revealInvisible(item.target)}</code>
                    </p>
                  )}
                </div>
                {onFix && item.fixes.length > 0 && (
                  <span className="pp-fixes">
                    {item.fixes.map((fix) => (
                      <Button
                        key={fix.label}
                        size="sm"
                        onClick={() => onFix(part.id, item, fix)}
                        aria-label={`${fix.label}: ${RULE_LABELS[item.rule]} in ${part.name}`}
                      >
                        {fix.label}
                      </Button>
                    ))}
                  </span>
                )}
              </li>
            ))}
          </ul>
        </section>
      ))}
    </div>
  )
}
