/**
 * Monaco's own code navigation entries, taken out of the editor's context menu (wave M3b review, N21-1). Its
 * "Go to Definition" asked the provider straight and said "No definition found" where F12 says why (not indexed,
 * busy, no symbol), and it showed the key of "Implementations and overrides". The editor's own actions have the
 * entries instead, with their keys. Written against the two parts of Monaco's menu registry it reads, so it tests
 * without Monaco.
 */

/** A menu entry as Monaco's registry holds it: a command, or a submenu. */
export interface MenuItemLike {
  command?: { id: string; title?: unknown }
  submenu?: unknown
  title?: unknown
}

export interface MenuRegistryLike {
  getMenuItems(id: unknown): MenuItemLike[]
}

export interface MenuIdsLike {
  EditorContext: unknown
  EditorContextPeek: unknown
}

/** Monaco's navigation commands. The editor's own actions take their keys and their place in the menu. */
export const MONACO_NAVIGATION_COMMANDS: ReadonlySet<string> = new Set([
  'editor.action.revealDefinition',
  'editor.action.revealDeclaration',
  'editor.action.goToTypeDefinition',
  'editor.action.goToImplementation',
  'editor.action.goToReferences',
  'editor.action.peekDefinition',
  'editor.action.peekDeclaration',
  'editor.action.peekTypeDefinition',
  'editor.action.peekImplementation',
  'editor.action.referenceSearch.trigger',
])

const patched = new WeakSet<object>()

/**
 * Leaves Monaco's navigation commands and its "Peek" submenu out of the editor context menu, for every editor of
 * the page. The menu is read from the registry each time it opens, so this holds for menus not built yet. Once per
 * registry.
 */
export function hideMonacoNavigation(registry: MenuRegistryLike, ids: MenuIdsLike): void {
  if (patched.has(registry)) return
  patched.add(registry)
  const original = registry.getMenuItems.bind(registry)
  registry.getMenuItems = (id) => {
    const items = original(id)
    if (id !== ids.EditorContext) return items
    return items.filter(
      (item) =>
        item.submenu !== ids.EditorContextPeek &&
        !(item.command && MONACO_NAVIGATION_COMMANDS.has(item.command.id)),
    )
  }
}
