import { createContext, useContext } from 'react'

/**
 * Where Radix portals mount (wave UXa review, UX6-1). Null means `document.body`. A modal `<dialog>` sits in the
 * top layer, above anything portalled to the body, so a tooltip or menu inside it must mount inside it, or it opens
 * out of sight and its Escape handler takes the Escape meant for the dialog.
 */
export const PortalContainerContext = createContext<HTMLElement | null>(null)

export function usePortalContainer(): HTMLElement | undefined {
  return useContext(PortalContainerContext) ?? undefined
}
