import { useState, type FormEvent } from 'react'
import type { components } from '../../../api/schema'
import { Button } from '../../../ui'
import type { Selection } from '../../edits'
import { revealBidi } from '../../review/markdown'

type ChangedFile = components['schemas']['ChangedFile']

interface SelectionPickerProps {
  files: readonly ChangedFile[]
  head: string | undefined
  onPick: (selection: Selection) => void
  onCancel: () => void
}

/** Picks the lines a new finding goes on, by hand: a changed file, a side and a line range. */
export function SelectionPicker({ files, head, onPick, onCancel }: SelectionPickerProps) {
  const [path, setPath] = useState('')
  const [side, setSide] = useState<Selection['side']>('HEAD')
  const [start, setStart] = useState('')
  const [end, setEnd] = useState('')

  const chosen = path || files[0]?.path || ''
  const from = Number(start)
  const to = end === '' ? from : Number(end)
  const valid =
    chosen !== '' && Number.isInteger(from) && from >= 1 && Number.isInteger(to) && to >= from

  const submit = (e: FormEvent) => {
    e.preventDefault()
    if (!valid) return
    onPick({ path: chosen, side, lines: { start: from, end: to }, ...(head ? { head } : {}) })
  }

  return (
    <form className="selection-picker pane-form" aria-label="Pick lines" onSubmit={submit}>
      <p className="pane-form-note">
        Pick the lines, or use &quot;Add finding here&quot; in a file opened in the editor.
      </p>
      <label>
        File
        <select value={chosen} onChange={(e) => setPath(e.target.value)}>
          {files.map((f) => (
            <option key={f.path} value={f.path}>
              {revealBidi(f.path)}
            </option>
          ))}
        </select>
      </label>
      <div className="pane-form-row">
        <label>
          Side
          <select value={side} onChange={(e) => setSide(e.target.value as Selection['side'])}>
            <option value="HEAD">head</option>
            <option value="BASE">base</option>
          </select>
        </label>
        <label>
          From line
          <input inputMode="numeric" value={start} onChange={(e) => setStart(e.target.value)} />
        </label>
        <label>
          To line
          <input inputMode="numeric" value={end} onChange={(e) => setEnd(e.target.value)} />
        </label>
      </div>
      <div className="pane-form-buttons">
        <Button type="submit" size="sm" variant="primary" disabled={!valid}>
          Continue
        </Button>
        <Button size="sm" onClick={onCancel}>
          Cancel
        </Button>
      </div>
    </form>
  )
}
