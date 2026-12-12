import {
  useCallback,
  useEffect,
  useLayoutEffect,
  useMemo,
  useRef,
  useState,
  type CSSProperties,
  type KeyboardEvent,
  type Ref,
} from 'react'
import { Icon } from '../../../ui'
import { kindSpec, TreeBadges, type KindCount } from '../../annotations'
import { revealBidi } from '../../review/markdown'
import { useTreeListing } from './api'
import {
  ancestorsOf,
  indexChanged,
  rowsOf,
  type ChangedFile,
  type ChangedIndex,
  type TreeRow,
} from './model'
import '../workspace.css'

/** A file's annotations in the tree (REF-3): a count per kind, findings with their worst severity. */
export type TreeBadgeCounts = readonly KindCount[]

export interface RepoTreeProps {
  /** The commit to list: the PR's head, or the code screen's commit. */
  sha: string | undefined
  /** The PR's changed files, placed in the tree and marked. None on the code screen. */
  changed?: readonly ChangedFile[]
  /** Each file's badges by kind and severity, drawn by the annotation registry. Without them, the list's count. */
  badges?: ReadonlyMap<string, TreeBadgeCounts>
  /** The file shown in the centre pane: selected, and kept in view when it changes. */
  selectedPath?: string
  /**
   * The selection came from scrolling the diff, not from a jump: it never opens a folder the user closed
   * (wave UXb review, U8-2).
   */
  followingScroll?: boolean
  changedOnly?: boolean
  onOpen: (row: TreeRow) => void
  /** The tree's accessible name. */
  label: string
  /** The name of the navigation landmark around it, the label unless given. */
  navLabel?: string
  treeRef?: Ref<HTMLUListElement>
}

const CHANGE_WORDS: Record<ChangedFile['change'], string> = {
  ADDED: 'added',
  MODIFIED: 'modified',
  DELETED: 'deleted',
  RENAMED: 'renamed',
  COPIED: 'copied',
}

const NO_FILES: readonly ChangedFile[] = []

/**
 * The repository at a commit as a lazy tree (P5, UX §1.1): a folder is listed when it opens, and its listing leaves
 * the cache once it has been closed for a minute. The PR's changed files sit where they are, with a change dot, the
 * findings count and the viewed mark. Deleted files appear where they were. The folders on the path to a changed
 * file start open. Keyboard: the WAI-ARIA tree pattern (arrows, Home, End, Enter). Names are untrusted: text only,
 * with bidi controls shown, never applied.
 */
export function RepoTree({
  sha,
  changed = NO_FILES,
  badges,
  selectedPath,
  followingScroll = false,
  changedOnly = false,
  onOpen,
  label,
  navLabel,
  treeRef,
}: RepoTreeProps) {
  const index = useMemo(() => indexChanged(changed), [changed])
  const [expanded, setExpanded] = useState<ReadonlySet<string>>(
    () => new Set([...index.dirs, ...(selectedPath ? ancestorsOf(selectedPath) : [])]),
  )
  // The changed files arrive after the first render: their folders open once, then the user decides
  const seeded = useRef(index)
  useEffect(() => {
    if (seeded.current === index) return
    seeded.current = index
    setExpanded((was) => new Set([...was, ...index.dirs]))
  }, [index])
  // Folders the user closed: scrolling the diff into one leaves it closed (U8-2)
  const closedByUser = useRef(new Set<string>())
  // A file opened elsewhere (the code screen's navigation, a jump) opens the folders down to it
  useEffect(() => {
    if (!selectedPath) return
    const missing = ancestorsOf(selectedPath).filter(
      (dir) => !expanded.has(dir) && !(followingScroll && closedByUser.current.has(dir)),
    )
    if (missing.length > 0) setExpanded((was) => new Set([...was, ...missing]))
    // Only when the selection moves: a folder the user closes stays closed
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [selectedPath])

  const [focusPath, setFocusPath] = useState(selectedPath)
  const own = useRef<HTMLUListElement | null>(null)
  const setRef = useCallback(
    (node: HTMLUListElement | null) => {
      own.current = node
      if (typeof treeRef === 'function') treeRef(node)
      else if (treeRef) (treeRef as { current: HTMLUListElement | null }).current = node
    },
    [treeRef],
  )

  const toggle = useCallback((path: string, open?: boolean) => {
    setExpanded((was) => {
      const next = new Set(was)
      if (open ?? !next.has(path)) {
        next.add(path)
        closedByUser.current.delete(path)
      } else {
        next.delete(path)
        closedByUser.current.add(path)
      }
      return next
    })
  }, [])

  // One tab stop: the focused item, else the selected one, else the first
  useLayoutEffect(() => {
    const items = treeItems(own.current)
    if (items.length === 0) return
    if (!items.some((item) => item.dataset.path === focusPath)) {
      const fallback = items.find((item) => item.dataset.path === selectedPath) ?? items[0]
      setFocusPath(fallback.dataset.path)
    }
  })

  // The selection follows the diff: the tree scrolls only when the item is out of its view, never otherwise. A
  // selection whose row is not listed yet (a `?file=` link, a folder still loading) is scrolled to once it appears
  // (U8-2)
  useEffect(() => {
    if (!selectedPath) return
    const tree = own.current
    const reach = () => {
      const item = treeItems(own.current).find((el) => el.dataset.path === selectedPath)
      const row = item?.querySelector<HTMLElement>(':scope > .tree-row')
      const pane = own.current?.closest<HTMLElement>('.repo-tree-scroll')
      if (!row || !pane) return false
      const box = row.getBoundingClientRect()
      const view = pane.getBoundingClientRect()
      if (box.top < view.top || box.bottom > view.bottom) row.scrollIntoView?.({ block: 'nearest' })
      return true
    }
    if (reach() || !tree || typeof MutationObserver === 'undefined') return
    const observer = new MutationObserver(() => {
      if (reach()) stop()
    })
    const timer = setTimeout(() => stop(), 10_000)
    function stop() {
      observer.disconnect()
      clearTimeout(timer)
    }
    observer.observe(tree, { childList: true, subtree: true })
    return stop
  }, [selectedPath])

  const onKeyDown = (event: KeyboardEvent<HTMLUListElement>) => {
    // A key on a control in the tree, such as a folder's Try again, is the control's
    if ((event.target as HTMLElement).closest('button, a, input')) return
    const item = (event.target as HTMLElement).closest<HTMLElement>('[role="treeitem"]')
    if (!item || !own.current) return
    const items = treeItems(own.current)
    const at = items.indexOf(item)
    const path = item.dataset.path ?? ''
    const isDir = item.getAttribute('aria-expanded') !== null
    const open = item.getAttribute('aria-expanded') === 'true'
    const move = (target: HTMLElement | undefined) => {
      if (!target) return
      setFocusPath(target.dataset.path)
      target.focus()
    }
    switch (event.key) {
      case 'ArrowDown':
        move(items[at + 1])
        break
      case 'ArrowUp':
        move(items[at - 1])
        break
      case 'Home':
        move(items[0])
        break
      case 'End':
        move(items[items.length - 1])
        break
      case 'ArrowRight': {
        const child = items[at + 1]
        if (isDir && !open) toggle(path, true)
        else if (isDir && child?.parentElement?.closest('[role="treeitem"]') === item) move(child)
        break
      }
      case 'ArrowLeft':
        if (isDir && open) toggle(path, false)
        else move(item.parentElement?.closest<HTMLElement>('[role="treeitem"]') ?? undefined)
        break
      case 'Enter':
      case ' ':
        // As a click on the row: a folder opens or closes, a file opens
        item.querySelector<HTMLElement>(':scope > .tree-row, :scope > * > .tree-row')?.click()
        break
      default:
        return
    }
    event.preventDefault()
  }

  const context: LevelContext = {
    sha,
    index,
    badges,
    selectedPath,
    focusPath,
    changedOnly,
    expanded,
    toggle,
    open: (row) => {
      setFocusPath(row.path)
      onOpen(row)
    },
    focus: setFocusPath,
  }

  return (
    <nav className="repo-tree" aria-label={navLabel ?? label}>
      <ul role="tree" aria-label={label} className="tree-list" ref={setRef} onKeyDown={onKeyDown}>
        <Level dir="" level={1} context={context} />
      </ul>
    </nav>
  )
}

function treeItems(root: HTMLElement | null): HTMLElement[] {
  return root ? [...root.querySelectorAll<HTMLElement>('[role="treeitem"]')] : []
}

interface LevelContext {
  sha: string | undefined
  index: ChangedIndex
  badges?: ReadonlyMap<string, TreeBadgeCounts>
  selectedPath?: string
  focusPath?: string
  changedOnly: boolean
  expanded: ReadonlySet<string>
  toggle: (path: string, open?: boolean) => void
  open: (row: TreeRow) => void
  focus: (path: string) => void
}

/** One folder's rows. Its listing is asked for while it is shown, and only in the whole-repository view. */
function Level({ dir, level, context }: { dir: string; level: number; context: LevelContext }) {
  const listing = useTreeListing(context.sha, dir, !context.changedOnly)
  const rows = useMemo(
    () => rowsOf(dir, listing.data?.entries, context.index, context.changedOnly),
    [dir, listing.data, context.index, context.changedOnly],
  )
  const depth = { '--depth': level - 1 } as CSSProperties
  const pending = !context.changedOnly && listing.isPending && context.sha !== undefined
  return (
    <>
      {rows.map((row) => (
        <Item key={row.path} row={row} level={level} context={context} />
      ))}
      {pending && (
        <li role="none" className="tree-note" style={depth}>
          Loading...
        </li>
      )}
      {listing.isError && (
        <li role="none" className="tree-note tree-error" style={depth}>
          {level === 1
            ? 'Could not list the repository at this commit.'
            : 'Could not list this folder.'}{' '}
          <button type="button" className="tree-retry" onClick={() => void listing.refetch()}>
            Try again
          </button>
        </li>
      )}
      {listing.data?.truncated && (
        <li role="none" className="tree-note" style={depth}>
          Only the first {listing.data.entries.length} entries are listed.
        </li>
      )}
      {!pending && !listing.isError && rows.length === 0 && level === 1 && (
        <li role="none" className="tree-note" style={depth}>
          {context.changedOnly ? 'No changed files.' : 'Nothing at this commit.'}
        </li>
      )}
    </>
  )
}

function Item({ row, level, context }: { row: TreeRow; level: number; context: LevelContext }) {
  const isDir = row.kind === 'DIR'
  const open = isDir && context.expanded.has(row.path)
  const selected = context.selectedPath === row.path
  const change = row.change
  // The annotations' badges once loaded, else the files list's own findings count
  const badges = change ? context.badges?.get(row.path) : undefined
  const count = badges ? 0 : (change?.findingCount ?? 0)
  const name = revealBidi(row.name)
  const style = { '--depth': level - 1 } as CSSProperties

  const classes = [
    'tree-item',
    change ? `tree-changed tree-change-${change.change.toLowerCase()}` : undefined,
    change?.viewed ? 'tree-viewed' : undefined,
    row.hasChanges ? 'tree-has-changes' : undefined,
  ]
    .filter(Boolean)
    .join(' ')

  const describe = [
    revealBidi(row.path),
    change ? CHANGE_WORDS[change.change] : undefined,
    count > 0 ? `${count} ${count === 1 ? 'finding' : 'findings'}` : undefined,
    ...(badges ?? []).map((b) => {
      const spec = kindSpec(b.kind)
      return `${b.count} ${(b.count === 1 ? spec.label : spec.plural).toLowerCase()}`
    }),
    change?.viewed ? 'viewed' : undefined,
  ]
    .filter(Boolean)
    .join(' · ')

  const content = (
    <div
      className="tree-row"
      style={style}
      onClick={() => {
        context.focus(row.path)
        if (isDir) context.toggle(row.path)
        else context.open(row)
      }}
    >
      <span className="tree-twisty" aria-hidden="true">
        {isDir && <Icon name={open ? 'chevron-down' : 'chevron-right'} size={12} />}
      </span>
      <Icon name={isDir ? 'folder' : 'file'} size={16} className="tree-icon" />
      <span className="tree-name">{name}</span>
      {change && (
        <span
          className={`tree-dot tree-dot-${change.change.toLowerCase()}`}
          role="img"
          aria-label={CHANGE_WORDS[change.change]}
        />
      )}
      {badges && <TreeBadges counts={badges} />}
      {count > 0 && (
        <span
          className="tree-findings sk-tone-neutral"
          aria-label={`${count} ${count === 1 ? 'finding' : 'findings'}`}
        >
          {count}
        </span>
      )}
      {change?.viewed && <Icon name="eye" size={12} label="viewed" className="tree-viewed-mark" />}
      {isDir && row.hasChanges && !open && (
        <span className="tree-dir-dot" role="img" aria-label="holds changed files" />
      )}
    </div>
  )

  return (
    <li
      role="treeitem"
      className={classes}
      aria-level={level}
      aria-expanded={isDir ? open : undefined}
      aria-selected={isDir ? undefined : selected}
      aria-label={isDir ? name : undefined}
      tabIndex={context.focusPath === row.path ? 0 : -1}
      data-path={row.path}
      // A tree of up to 2,000 rows a folder: the browser's own tooltip names a file in full, at no cost per row
      title={isDir ? undefined : describe}
    >
      {content}
      {open && (
        <ul role="group" className="tree-list">
          <Level dir={row.path} level={level + 1} context={context} />
        </ul>
      )}
    </li>
  )
}
