import type { TreeNode } from '../model/tree'
import type { FindingSummary } from '../model/zones'
import type { ChangedFile } from '../types'

interface FileTreeProps {
  nodes: readonly TreeNode[]
  findings: ReadonlyMap<string, FindingSummary>
  focusedPath?: string
  onSelect: (path: string) => void
}

const CHANGE_LETTERS: Record<ChangedFile['change'], string> = {
  ADDED: 'A',
  MODIFIED: 'M',
  DELETED: 'D',
  RENAMED: 'R',
  COPIED: 'C',
}

/** The changed files as a tree, with change kind, finding count and viewed state per file. */
export function FileTree({ nodes, findings, focusedPath, onSelect }: FileTreeProps) {
  return (
    <nav className="file-tree" aria-label="Changed files">
      <TreeList nodes={nodes} findings={findings} focusedPath={focusedPath} onSelect={onSelect} />
    </nav>
  )
}

function TreeList({ nodes, findings, focusedPath, onSelect }: FileTreeProps) {
  return (
    <ul>
      {nodes.map((node) =>
        node.type === 'dir' ? (
          <li key={`d:${node.path}`} className="file-tree-dir">
            <details open>
              <summary>{node.name}</summary>
              <TreeList
                nodes={node.children}
                findings={findings}
                focusedPath={focusedPath}
                onSelect={onSelect}
              />
            </details>
          </li>
        ) : (
          <li key={`f:${node.path}`}>
            <FileItem
              name={node.name}
              file={node.file}
              findings={findings.get(node.path)}
              focused={focusedPath === node.path}
              onSelect={onSelect}
            />
          </li>
        ),
      )}
    </ul>
  )
}

function FileItem({
  name,
  file,
  findings,
  focused,
  onSelect,
}: {
  name: string
  file: ChangedFile
  findings?: FindingSummary
  focused: boolean
  onSelect: (path: string) => void
}) {
  const count = findings?.count ?? file.findingCount ?? 0
  return (
    <button
      type="button"
      className={`file-tree-file${file.viewed ? ' viewed' : ''}`}
      aria-current={focused ? 'true' : undefined}
      title={file.path}
      data-path={file.path}
      onClick={() => onSelect(file.path)}
    >
      <span
        className={`change-letter change-${file.change.toLowerCase()}`}
        aria-label={file.change.toLowerCase()}
      >
        {CHANGE_LETTERS[file.change]}
      </span>
      <span className="file-tree-name">{name}</span>
      {count > 0 && (
        <span
          className={`finding-count severity-${(findings?.worst ?? 'NIT').toLowerCase()}`}
          aria-label={`${count} ${count === 1 ? 'finding' : 'findings'}`}
        >
          {count}
        </span>
      )}
      {file.viewed && (
        <span className="file-tree-viewed" aria-label="viewed">
          ✓
        </span>
      )}
    </button>
  )
}
