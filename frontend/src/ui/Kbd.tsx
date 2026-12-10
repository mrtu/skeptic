import { Fragment } from 'react'
import { describeKeys, splitKeys } from './shortcuts'

/**
 * Keys as they are pressed: `"g q"` is a sequence, `"shift+d"` a chord (UX §1.7). Each key is a `<kbd>`, modifiers
 * as Mac symbols, and the whole has a spoken name ("g then q", "Shift D").
 */
export function Kbd({ keys, className }: { keys: string; className?: string }) {
  const steps = splitKeys(keys)
  return (
    <span
      className={['sk-kbd-group', className].filter(Boolean).join(' ')}
      aria-label={describeKeys(keys)}
      role="img"
    >
      {steps.map((step, i) => (
        <Fragment key={i}>
          {i > 0 && <span className="sk-kbd-then">then</span>}
          <kbd className="sk-kbd">{step.symbol}</kbd>
        </Fragment>
      ))}
    </span>
  )
}
