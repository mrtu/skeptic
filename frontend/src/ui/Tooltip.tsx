import * as RadixTooltip from '@radix-ui/react-tooltip'
import { createContext, useContext, type ReactElement, type ReactNode } from 'react'
import { usePortalContainer } from './portal'

/** Hover opens after this long (UX §1.6). Keyboard focus opens at once. */
export const TOOLTIP_DELAY_MS = 400

/** After one tooltip closes, a neighbour opens at once for this long. */
const SKIP_DELAY_MS = 300

const InProvider = createContext(false)

/**
 * One provider at the app's root, so tooltips share the delay: moving between neighbours opens the next at once.
 * A tooltip outside it brings its own.
 */
export function TooltipProvider({ children }: { children: ReactNode }) {
  return (
    <RadixTooltip.Provider
      delayDuration={TOOLTIP_DELAY_MS}
      skipDelayDuration={SKIP_DELAY_MS}
      disableHoverableContent
    >
      <InProvider.Provider value={true}>{children}</InProvider.Provider>
    </RadixTooltip.Provider>
  )
}

export interface TooltipProps {
  /**
   * Text only (UX §1.6): app text, or untrusted text, which React renders as a text node. Never Markdown or HTML,
   * and never interactive content: a tooltip that needs a link is a popover.
   */
  content: string
  /** The element it describes. It must take a ref and the focus and pointer handlers, as a DOM element does. */
  children: ReactElement
  side?: 'top' | 'right' | 'bottom' | 'left'
  align?: 'start' | 'center' | 'end'
}

/**
 * The app's one tooltip (UX §1.6): opens after 400 ms on hover, at once on keyboard focus, closes on Escape, and
 * names itself to assistive technology through `aria-describedby`.
 */
export function Tooltip({ content, children, side = 'top', align = 'center' }: TooltipProps) {
  const provided = useContext(InProvider)
  // Inside a modal dialog, in the dialog: the top layer would hide it otherwise (UX6-1)
  const container = usePortalContainer()
  const tooltip = (
    <RadixTooltip.Root>
      <RadixTooltip.Trigger asChild>{children}</RadixTooltip.Trigger>
      <RadixTooltip.Portal container={container}>
        <RadixTooltip.Content
          className="sk-tooltip"
          side={side}
          align={align}
          sideOffset={4}
          collisionPadding={8}
        >
          {content}
          <RadixTooltip.Arrow className="sk-tooltip-arrow" width={8} height={4} />
        </RadixTooltip.Content>
      </RadixTooltip.Portal>
    </RadixTooltip.Root>
  )
  return provided ? tooltip : <TooltipProvider>{tooltip}</TooltipProvider>
}
