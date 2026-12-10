import { describe, expect, it } from 'vitest'
import { hideMonacoNavigation, MONACO_NAVIGATION_COMMANDS, type MenuItemLike } from './menu'

/** The two parts of Monaco's menu registry the module uses, as `platform/actions/common/actions.js` has them. */
function fakeRegistry() {
  const MenuId = { EditorContext: { id: 'EditorContext' }, EditorContextPeek: { id: 'Peek' } }
  const items = new Map<unknown, MenuItemLike[]>([
    [
      MenuId.EditorContext,
      [
        { command: { id: 'editor.action.revealDefinition', title: 'Go to Definition' } },
        { command: { id: 'editor.action.goToReferences', title: 'Go to References' } },
        { command: { id: 'editor.action.goToImplementation', title: 'Go to Implementations' } },
        { submenu: MenuId.EditorContextPeek, title: 'Peek' },
        { command: { id: 'skeptic.goToDefinition', title: 'Go to definition' } },
        { command: { id: 'editor.action.clipboardCopyAction', title: 'Copy' } },
      ],
    ],
    [MenuId.EditorContextPeek, [{ command: { id: 'editor.action.peekDefinition' } }]],
  ])
  const registry = {
    getMenuItems: (id: unknown): MenuItemLike[] => [...(items.get(id) ?? [])],
  }
  const titles = (id: unknown) => registry.getMenuItems(id).map((i) => i.command?.title ?? i.title)
  return { MenuId, registry, titles }
}

describe("Monaco's own navigation entries (wave M3b review, N21-1)", () => {
  it('leaves Go to Definition, its siblings and the Peek submenu out of the context menu', () => {
    const { MenuId, registry, titles } = fakeRegistry()
    hideMonacoNavigation(registry, MenuId)
    expect(titles(MenuId.EditorContext)).toEqual(['Go to definition', 'Copy'])
  })

  it('hides them once however often it is called, and leaves other menus alone', () => {
    const { MenuId, registry, titles } = fakeRegistry()
    hideMonacoNavigation(registry, MenuId)
    hideMonacoNavigation(registry, MenuId)
    expect(titles(MenuId.EditorContext)).toEqual(['Go to definition', 'Copy'])
    expect(registry.getMenuItems(MenuId.EditorContextPeek)).toHaveLength(1)
  })

  it('names the commands whose keys the editor takes over', () => {
    expect([...MONACO_NAVIGATION_COMMANDS]).toEqual(
      expect.arrayContaining([
        'editor.action.revealDefinition',
        'editor.action.peekDefinition',
        'editor.action.goToReferences',
        'editor.action.goToImplementation',
      ]),
    )
  })
})
