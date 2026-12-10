import { useCallback, useEffect, useId, useRef, useState, type ReactNode } from 'react'
import { IconButton } from './Button'
import { PortalContainerContext } from './portal'

export interface DialogProps {
  open: boolean
  /** Called on Escape, the close button, a click on the backdrop, or `form method="dialog"`. */
  onClose: () => void
  title: string
  children: ReactNode
  /** Buttons, right-aligned under the body. */
  footer?: ReactNode
  /** `sm` 400 px, `md` 560 px (the default), `lg` 800 px, each at most the viewport. */
  width?: 'sm' | 'md' | 'lg'
  className?: string
}

/**
 * A modal on the native `<dialog>` with `showModal()` (UX §2.3): the browser traps focus, closes on Escape and
 * draws the backdrop, with no dependency. Focus returns to where it was when it closes.
 *
 * Focus starts on the body, not on the Close button, so no tooltip opens with the dialog and the first Escape
 * closes it. Tooltips and menus inside mount in the dialog, which is in the top layer (wave UXa review, UX6-1).
 *
 * Opened from a menu item, focus returns to the menu's trigger, since the item is gone by then. A layer still open
 * outside the dialog, such as the trigger's tooltip as it closes, never takes the first Escape (wave UXb, U7-7).
 */

/** Where focus goes back to: the element focused at opening, or for a menu item, the menu's trigger. */
function returnTarget(active: Element | null): Element | null {
  const menu = active?.closest('[role="menu"]')
  if (!menu?.id) return active
  return document.querySelector(`[aria-controls="${CSS.escape(menu.id)}"]`) ?? active
}

/** A Radix layer (tooltip, menu) open outside the dialog, whose Escape handler would win over the dialog's. */
function layerOutside(dialog: HTMLDialogElement): boolean {
  return [...document.querySelectorAll('[data-radix-popper-content-wrapper]')].some(
    (layer) => !dialog.contains(layer),
  )
}
export function Dialog({
  open,
  onClose,
  title,
  children,
  footer,
  width = 'md',
  className,
}: DialogProps) {
  const ref = useRef<HTMLDialogElement | null>(null)
  const [element, setElement] = useState<HTMLDialogElement | null>(null)
  const bodyRef = useRef<HTMLDivElement>(null)
  const titleId = useId()
  const onCloseRef = useRef(onClose)
  const openRef = useRef(open)
  // Where the last press started: a backdrop click must start and end on the backdrop (UX6-7)
  const pressedOnBackdrop = useRef(false)
  const closingItself = useRef(false)
  useEffect(() => {
    onCloseRef.current = onClose
    openRef.current = open
  })
  const setRef = useCallback((node: HTMLDialogElement | null) => {
    ref.current = node
    setElement(node)
  }, [])

  useEffect(() => {
    const dialog = ref.current
    if (!dialog) return
    if (open && !dialog.open) {
      const returnTo = returnTarget(document.activeElement)
      // A field the content focused as it mounted keeps the focus, anything else starts on the body
      const body = bodyRef.current
      const keep =
        body && returnTo instanceof HTMLElement && body.contains(returnTo) ? returnTo : body
      if (typeof dialog.showModal === 'function') dialog.showModal()
      else dialog.setAttribute('open', '')
      keep?.focus()
      // Before the layers' own capture listeners on the document: an Escape goes to the dialog when the only
      // layers open are outside it
      const escape = (event: KeyboardEvent) => {
        if (event.key !== 'Escape' || !dialog.open || !layerOutside(dialog)) return
        if (dialog.querySelector('[data-radix-popper-content-wrapper]')) return
        event.preventDefault()
        event.stopPropagation()
        onCloseRef.current()
      }
      window.addEventListener('keydown', escape, { capture: true })
      return () => {
        window.removeEventListener('keydown', escape, { capture: true })
        if (dialog.open) {
          // Our own close is never reported, whether the event comes at once or later
          closingItself.current = true
          if (typeof dialog.close === 'function') dialog.close()
          else dialog.removeAttribute('open')
          closingItself.current = false
        }
        if (returnTo instanceof HTMLElement && returnTo.isConnected && !body?.contains(returnTo)) {
          returnTo.focus()
        }
      }
    }
  }, [open])

  return (
    <dialog
      ref={setRef}
      aria-labelledby={titleId}
      className={['sk-dialog', `sk-dialog-${width}`, className].filter(Boolean).join(' ')}
      onClose={() => {
        // Also fires when the parent closed it: only a close the parent did not ask for is reported. A dialog open
        // again by then did not close (StrictMode closes and reopens it as it mounts)
        if (openRef.current && !closingItself.current && !ref.current?.open) onCloseRef.current()
      }}
      onCancel={(event) => {
        // Escape: the parent decides, through `open`
        event.preventDefault()
        onCloseRef.current()
      }}
      onPointerDown={(event) => {
        pressedOnBackdrop.current = event.target === ref.current
      }}
      onClick={(event) => {
        // A click on the dialog element itself, outside its content box, is a click on the backdrop. A drag that
        // started inside (selecting text in a field) and ended there is not
        const backdrop = event.target === ref.current && pressedOnBackdrop.current
        pressedOnBackdrop.current = false
        if (backdrop) onCloseRef.current()
      }}
    >
      {open && (
        <PortalContainerContext.Provider value={element}>
          <div className="sk-dialog-box">
            <header className="sk-dialog-header">
              <h2 id={titleId} className="sk-dialog-title">
                {title}
              </h2>
              <IconButton icon="x" label="Close" size="sm" onClick={() => onCloseRef.current()} />
            </header>
            <div ref={bodyRef} className="sk-dialog-body" tabIndex={-1}>
              {children}
            </div>
            {footer && <footer className="sk-dialog-footer">{footer}</footer>}
          </div>
        </PortalContainerContext.Provider>
      )}
    </dialog>
  )
}
