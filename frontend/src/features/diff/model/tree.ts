import type { ChangedFile } from '../types'

export type TreeNode =
  | { type: 'dir'; name: string; path: string; children: TreeNode[] }
  | { type: 'file'; name: string; path: string; file: ChangedFile }

interface MutableDir {
  dirs: Map<string, MutableDir>
  files: ChangedFile[]
}

/**
 * The changed files as a directory tree, directories before files, each sorted by name. A chain of
 * directories with one child directory each folds into one node (`a/b/c`), as GitHub does.
 */
export function buildTree(files: readonly ChangedFile[]): TreeNode[] {
  const root: MutableDir = { dirs: new Map(), files: [] }
  for (const file of files) {
    const parts = file.path.split('/')
    let dir = root
    for (const part of parts.slice(0, -1)) {
      let next = dir.dirs.get(part)
      if (!next) {
        next = { dirs: new Map(), files: [] }
        dir.dirs.set(part, next)
      }
      dir = next
    }
    dir.files.push(file)
  }
  return children(root, '')
}

function children(dir: MutableDir, prefix: string): TreeNode[] {
  const nodes: TreeNode[] = []
  for (const name of [...dir.dirs.keys()].sort()) {
    let label = name
    let current = dir.dirs.get(name)!
    while (current.files.length === 0 && current.dirs.size === 1) {
      const [onlyName, only] = [...current.dirs.entries()][0]
      label = `${label}/${onlyName}`
      current = only
    }
    const path = prefix + label
    nodes.push({ type: 'dir', name: label, path, children: children(current, `${path}/`) })
  }
  const files = [...dir.files].sort((a, b) => (a.path < b.path ? -1 : a.path > b.path ? 1 : 0))
  for (const file of files) {
    nodes.push({ type: 'file', name: file.path.slice(prefix.length), path: file.path, file })
  }
  return nodes
}

/** Files in tree order, so the stacked diff reads in the same order as the tree. */
export function filesInTreeOrder(nodes: readonly TreeNode[]): ChangedFile[] {
  const out: ChangedFile[] = []
  const walk = (list: readonly TreeNode[]) => {
    for (const node of list) {
      if (node.type === 'file') out.push(node.file)
      else walk(node.children)
    }
  }
  walk(nodes)
  return out
}
