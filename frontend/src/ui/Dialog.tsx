import { useEffect, useId, useRef, type ReactNode } from 'react'
import { IconButton } from './Button'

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
 */
export function Dialog({
  open,
  onClose,
  title,
  children,
  footer,
  width = 'md',
  className,
}: DialogProps) {
  const ref = useRef<HTMLDialogElement>(null)
  const titleId = useId()
  const onCloseRef = useRef(onClose)
  const openRef = useRef(open)
  useEffect(() => {
    onCloseRef.current = onClose
    openRef.current = open
  })

  useEffect(() => {
    const dialog = ref.current
    if (!dialog) return
    if (open && !dialog.open) {
      const returnTo = document.activeElement
      if (typeof dialog.showModal === 'function') dialog.showModal()
      else dialog.setAttribute('open', '')
      return () => {
        if (dialog.open) {
          if (typeof dialog.close === 'function') dialog.close()
          else dialog.removeAttribute('open')
        }
        if (returnTo instanceof HTMLElement && returnTo.isConnected) returnTo.focus()
      }
    }
  }, [open])

  return (
    <dialog
      ref={ref}
      aria-labelledby={titleId}
      className={['sk-dialog', `sk-dialog-${width}`, className].filter(Boolean).join(' ')}
      onClose={() => {
        // Also fires when the parent closed it: only a close the parent did not ask for is reported
        if (openRef.current) onCloseRef.current()
      }}
      onCancel={(event) => {
        // Escape: the parent decides, through `open`
        event.preventDefault()
        onCloseRef.current()
      }}
      onClick={(event) => {
        // A click on the dialog element itself, outside its content box, is a click on the backdrop
        if (event.target === ref.current) onCloseRef.current()
      }}
    >
      {open && (
        <div className="sk-dialog-box">
          <header className="sk-dialog-header">
            <h2 id={titleId} className="sk-dialog-title">
              {title}
            </h2>
            <IconButton icon="x" label="Close" size="sm" onClick={() => onCloseRef.current()} />
          </header>
          <div className="sk-dialog-body">{children}</div>
          {footer && <footer className="sk-dialog-footer">{footer}</footer>}
        </div>
      )}
    </dialog>
  )
}
