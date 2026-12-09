import { indexProblem } from '../symbols'
import type { IndexState } from '../types'

/** The index state of an answer in plain words, or nothing when the index is ready and whole. */
export function IndexNotice({ index }: { index: IndexState }) {
  const problem = indexProblem(index)
  if (!problem) return null
  return (
    <p className={`code-index-notice code-index-${problem.level}`} role="status">
      {problem.text}
    </p>
  )
}

/** True when the answer says nothing about the code, so an empty list must not read as empty. */
export const notReady = (index: IndexState) => index.state !== 'READY'
