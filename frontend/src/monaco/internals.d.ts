// The one Monaco module outside its public API the app reads: the menu registry, to take Monaco's own navigation
// entries out of the editor's context menu (features/code/monaco/menu.ts). Only the parts used are declared.
declare module 'monaco-editor/esm/vs/platform/actions/common/actions.js' {
  import type { MenuIdsLike, MenuRegistryLike } from '../features/code/monaco/menu'

  export const MenuId: MenuIdsLike
  export const MenuRegistry: MenuRegistryLike
}
