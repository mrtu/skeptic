import type * as Monaco from 'monaco-editor/esm/vs/editor/editor.api.js'
import { attachCodeNavigation, type CodeNavigationOptions } from './navigation'

export interface DiffNavigationOptions extends Omit<CodeNavigationOptions, 'binding'> {
  /** The PR head: the modified side. */
  head: string
  /** The merge-base: the original side. Without it the original side has no navigation. */
  mergeBase?: string
  path: string
  /** The path at the merge-base, for a renamed file. */
  basePath?: string
}

/**
 * Code navigation on both sides of the PR diff editor: the modified side at the head, the original side at the
 * merge-base (DESIGN §11.3). For the focused file's `DiffEditor` `onMount`. Returns the function that undoes it.
 */
export function attachDiffNavigation(
  editor: Pick<Monaco.editor.IStandaloneDiffEditor, 'getModifiedEditor' | 'getOriginalEditor'>,
  { head, mergeBase, path, basePath, ...handlers }: DiffNavigationOptions,
): () => void {
  const detach = [
    attachCodeNavigation(editor.getModifiedEditor(), { ...handlers, binding: { sha: head, path } }),
  ]
  if (mergeBase) {
    detach.push(
      attachCodeNavigation(editor.getOriginalEditor(), {
        ...handlers,
        binding: { sha: mergeBase, path: basePath ?? path },
      }),
    )
  }
  return () => detach.forEach((undo) => undo())
}
