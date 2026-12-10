import { useId, useRef, useState, type KeyboardEvent, type ReactNode } from 'react'

export interface TabItem {
  id: string
  label: string
  /** A count after the label, such as open findings. */
  count?: number
  content: ReactNode
}

export interface TabsProps {
  /** The tab list's accessible name. */
  label: string
  tabs: readonly TabItem[]
  /** Controlled: the selected tab's id (from the URL, say). Uncontrolled without it. */
  selected?: string
  onSelect?: (id: string) => void
  /** The first tab unless set. */
  defaultSelected?: string
  className?: string
}

/**
 * Tabs on the WAI-ARIA pattern: one tab stop, arrows and Home and End move and select (automatic activation), each
 * panel labelled by its tab. Only the selected panel is rendered.
 */
export function Tabs({ label, tabs, selected, onSelect, defaultSelected, className }: TabsProps) {
  const [own, setOwn] = useState(defaultSelected ?? tabs[0]?.id)
  const current = selected ?? own
  const active = tabs.find((t) => t.id === current) ?? tabs[0]
  const base = useId()
  const refs = useRef(new Map<string, HTMLButtonElement>())

  const select = (id: string) => {
    if (selected === undefined) setOwn(id)
    onSelect?.(id)
  }

  const onKeyDown = (event: KeyboardEvent<HTMLDivElement>) => {
    // Command, Control or Option with an arrow belong to the browser and the system (history, words)
    if (event.metaKey || event.ctrlKey || event.altKey) return
    const index = tabs.findIndex((t) => t.id === active?.id)
    const target = {
      ArrowRight: (index + 1) % tabs.length,
      ArrowLeft: (index - 1 + tabs.length) % tabs.length,
      Home: 0,
      End: tabs.length - 1,
    }[event.key]
    if (target === undefined || tabs.length === 0) return
    event.preventDefault()
    const next = tabs[target]
    select(next.id)
    refs.current.get(next.id)?.focus()
  }

  return (
    <div className={['sk-tabs', className].filter(Boolean).join(' ')}>
      <div role="tablist" aria-label={label} className="sk-tab-list" onKeyDown={onKeyDown}>
        {tabs.map((tab) => {
          const isActive = tab.id === active?.id
          return (
            <button
              key={tab.id}
              ref={(node) => {
                if (node) refs.current.set(tab.id, node)
                else refs.current.delete(tab.id)
              }}
              type="button"
              role="tab"
              id={`${base}-tab-${tab.id}`}
              aria-selected={isActive}
              aria-controls={`${base}-panel-${tab.id}`}
              tabIndex={isActive ? 0 : -1}
              className="sk-tab"
              onClick={() => select(tab.id)}
            >
              {tab.label}
              {tab.count !== undefined && <span className="sk-counter">{tab.count}</span>}
            </button>
          )
        })}
      </div>
      {active && (
        <div
          role="tabpanel"
          id={`${base}-panel-${active.id}`}
          aria-labelledby={`${base}-tab-${active.id}`}
          className="sk-tab-panel"
          tabIndex={0}
        >
          {active.content}
        </div>
      )}
    </div>
  )
}
