import { DiffEditor } from '@monaco-editor/react'
// Monaco loads with this lazy chunk only (U3-2)
import '../../../monaco/setup'
import { languageOf } from '../../diff/model/placements'
import { CodeError, useSourceFile } from '../api'
import { shortSha } from '../location'

export interface CompareEditorProps {
  base: string
  sha: string
  path: string
  content: string
}

/** "Compare with base": the file at the base commit against the file shown. A lazy chunk. */
export default function CompareEditor({ base, sha, path, content }: CompareEditorProps) {
  const original = useSourceFile(base, path)
  if (original.isPending) return <p className="code-loading">Loading the base...</p>
  const missing =
    original.isError && original.error instanceof CodeError && original.error.status === 404
  if (original.isError && !missing) {
    return (
      <p className="code-error" role="alert">
        {original.error.message}
      </p>
    )
  }
  const text = original.data?.content ?? ''
  return (
    <div className="code-compare">
      <p className="code-note">
        {missing
          ? `There is no file at this path at ${shortSha(base)}, so the left side is empty.`
          : `${shortSha(base)} on the left, ${shortSha(sha)} on the right.`}
      </p>
      <DiffEditor
        height="75vh"
        language={languageOf(path)}
        original={text}
        modified={content}
        options={{
          readOnly: true,
          originalEditable: false,
          minimap: { enabled: false },
          scrollBeyondLastLine: false,
          automaticLayout: true,
        }}
      />
    </div>
  )
}
