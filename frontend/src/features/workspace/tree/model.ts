import type { components } from '../../../api/schema'

type Schemas = components['schemas']
export type ChangedFile = Schemas['ChangedFile']
export type TreeListing = Schemas['TreeListing']
export type TreeEntry = TreeListing['entries'][number]
export type EntryKind = TreeEntry['kind']

/** A row of the tree: an entry of the repository at the head, a changed file, or both. */
export interface TreeRow {
  /** The label: a name, or a folded chain of folders (`a/b/c`) in the changed-only view. */
  name: string
  path: string
  kind: EntryKind
  /** Set for a file the PR changes. A deleted one is not at the head, so only the PR places it. */
  change?: ChangedFile
  /** A folder that holds a changed file somewhere below it. */
  hasChanges: boolean
}

/** The PR's changed files, by path and by the folder they sit in, with every folder on the way. */
export interface ChangedIndex {
  byPath: ReadonlyMap<string, ChangedFile>
  /** Folder path (`''` for the root) to the names of its changed subfolders and its changed files. */
  children: ReadonlyMap<string, { dirs: ReadonlySet<string>; files: readonly ChangedFile[] }>
  /** Every folder on the path to a changed file: these start open (P5). */
  dirs: ReadonlySet<string>
}

export function parentOf(path: string): string {
  const slash = path.lastIndexOf('/')
  return slash < 0 ? '' : path.slice(0, slash)
}

export function nameOf(path: string): string {
  return path.slice(path.lastIndexOf('/') + 1)
}

/** The folders a path sits in, outermost first: `a/b/c.java` is in `a` and `a/b`. */
export function ancestorsOf(path: string): string[] {
  const parts = path.split('/')
  return parts.slice(0, -1).map((_, i) => parts.slice(0, i + 1).join('/'))
}

export function indexChanged(files: readonly ChangedFile[]): ChangedIndex {
  const byPath = new Map<string, ChangedFile>()
  const children = new Map<string, { dirs: Set<string>; files: ChangedFile[] }>()
  const dirs = new Set<string>()
  const at = (dir: string) => {
    let entry = children.get(dir)
    if (!entry) {
      entry = { dirs: new Set(), files: [] }
      children.set(dir, entry)
    }
    return entry
  }
  for (const file of files) {
    byPath.set(file.path, file)
    at(parentOf(file.path)).files.push(file)
    for (const dir of ancestorsOf(file.path)) {
      dirs.add(dir)
      at(parentOf(dir)).dirs.add(nameOf(dir))
    }
  }
  return { byPath, children, dirs }
}

/** Folders first, then by name, as the app lists them. */
export function compareRows(a: Pick<TreeRow, 'kind' | 'name'>, b: Pick<TreeRow, 'kind' | 'name'>) {
  const dirA = a.kind === 'DIR' ? 0 : 1
  const dirB = b.kind === 'DIR' ? 0 : 1
  if (dirA !== dirB) return dirA - dirB
  return a.name < b.name ? -1 : a.name > b.name ? 1 : 0
}

const join = (dir: string, name: string) => (dir === '' ? name : `${dir}/${name}`)

/**
 * The rows of one folder. In the whole-repository view, the folder's listing at the head with the PR's changes
 * placed in it: a deleted file, or a folder that only held deleted files, is not at the head and is added where it
 * was. In the changed-only view, the PR's files alone, and a chain of folders with one subfolder each folds into one
 * row, as GitHub does.
 */
export function rowsOf(
  dir: string,
  listing: readonly TreeEntry[] | undefined,
  index: ChangedIndex,
  changedOnly: boolean,
): TreeRow[] {
  const changed = index.children.get(dir)
  if (changedOnly) {
    const rows: TreeRow[] = []
    for (const name of changed?.dirs ?? []) {
      let label = name
      let path = join(dir, name)
      for (;;) {
        const inner = index.children.get(path)
        if (!inner || inner.files.length > 0 || inner.dirs.size !== 1) break
        const [only] = inner.dirs
        label = `${label}/${only}`
        path = join(path, only)
      }
      rows.push({ name: label, path, kind: 'DIR', hasChanges: true })
    }
    for (const file of changed?.files ?? []) {
      rows.push({
        name: nameOf(file.path),
        path: file.path,
        kind: 'FILE',
        change: file,
        hasChanges: false,
      })
    }
    return rows.sort(compareRows)
  }

  const rows = new Map<string, TreeRow>()
  for (const entry of listing ?? []) {
    rows.set(entry.path, {
      name: entry.name,
      path: entry.path,
      kind: entry.kind,
      ...(index.byPath.has(entry.path) ? { change: index.byPath.get(entry.path) } : {}),
      hasChanges: entry.kind === 'DIR' && index.dirs.has(entry.path),
    })
  }
  for (const name of changed?.dirs ?? []) {
    const path = join(dir, name)
    if (!rows.has(path)) rows.set(path, { name, path, kind: 'DIR', hasChanges: true })
  }
  for (const file of changed?.files ?? []) {
    if (!rows.has(file.path)) {
      rows.set(file.path, {
        name: nameOf(file.path),
        path: file.path,
        kind: 'FILE',
        change: file,
        hasChanges: false,
      })
    }
  }
  return [...rows.values()].sort(compareRows)
}
