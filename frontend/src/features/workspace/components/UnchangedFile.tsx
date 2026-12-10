import { lazy, Suspense } from 'react'
import { Button, Icon } from '../../../ui'
import { CodeError, useSourceFile } from '../../code/api'
import type { CodeAction } from '../../code/monaco/navigation'
import type { TrailEntry } from '../../code/trail'
import type { CodePosition } from '../../code/types'
import { revealBidi } from '../../review/markdown'

// Monaco loads with this lazy chunk, never with the entry bundle (U3-2)
const CodeEditor = lazy(() => import('../../code/components/CodeEditor'))

export interface UnchangedFileProps {
  sha: string
  path: string
  line?: number
  onBack: () => void
  onNavigate: (entry: TrailEntry) => void
  onAction?: (action: CodeAction, position: CodePosition) => void
  onCursor?: (position: CodePosition) => void
}

/**
 * A file the PR does not change, read-only in the centre pane (P5): the file at the head with code navigation, under
 * a bar that says so and leads back to the diff.
 */
export function UnchangedFile({
  sha,
  path,
  line,
  onBack,
  onNavigate,
  onAction,
  onCursor,
}: UnchangedFileProps) {
  const file = useSourceFile(sha, path)
  const data = file.data
  let body
  if (data === undefined) {
    body = file.isError ? (
      <p className="code-error" role="alert">
        {file.error instanceof CodeError && file.error.status === 404
          ? 'This file is not at the head of the PR.'
          : 'Could not load the file.'}
      </p>
    ) : (
      <p className="code-loading">Loading the file...</p>
    )
  } else if (data.binary) {
    body = <p className="code-note">This is a binary file, so it is not shown.</p>
  } else if (data.tooLarge || data.content === undefined) {
    body = <p className="code-note">This file is over 4 MiB, so it is not shown.</p>
  } else {
    body = (
      <Suspense fallback={<p className="code-loading">Opening the editor...</p>}>
        <CodeEditor
          sha={sha}
          path={path}
          content={data.content}
          line={line}
          onNavigate={onNavigate}
          onAction={onAction}
          onCursor={onCursor}
        />
      </Suspense>
    )
  }
  return (
    <section className="unchanged-file" aria-label={`${path}, not changed in this PR`}>
      <div className="unchanged-bar" role="status">
        <Icon name="info" size={16} />
        <span className="unchanged-path">{revealBidi(path)}</span>
        <span className="unchanged-note">Not changed in this PR. Read-only, at the head.</span>
        <span className="unchanged-spacer" />
        <Button size="sm" icon="arrow-left" onClick={onBack}>
          Back to diff
        </Button>
      </div>
      <div className="unchanged-body">{body}</div>
    </section>
  )
}
