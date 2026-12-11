import { useMutation } from '@tanstack/react-query'
import { useId, useState, type FormEvent } from 'react'
import { Button, Dialog } from '../../ui'
import { shortSymbol } from '../code/symbols'
import { FlowRefused, proposeFlow } from './api'
import {
  NOTE_MAX,
  TITLE_MAX,
  formErrors,
  pathModule,
  toNewFlow,
  type FlowPath,
  type RecordForm,
  type SymbolLocation,
} from './model'
import type { Proposal } from './types'

export interface RecordPathDialogProps {
  path: FlowPath
  /** The commit the path was traced at. */
  sha: string
  /** Each step's label in the graph: the entry point's display name, else the short symbol. */
  labelOf: (symbol: string) => string
  locationOf: (symbol: string) => SymbolLocation | undefined
  onClose: () => void
  onRecorded?: (proposal: Proposal) => void
}

/**
 * "Record this path" (DESIGN §10): the overlay question as the title, a note per step, and the module, then a
 * flow proposal for the user to approve in the overlay view. The server's refusals are shown as text.
 */
export function RecordPathDialog({
  path,
  sha,
  labelOf,
  locationOf,
  onClose,
  onRecorded,
}: RecordPathDialogProps) {
  const ids = useId()
  const [form, setForm] = useState<RecordForm>(() => ({
    title: '',
    module: pathModule(path),
    notes: path.symbols.map(() => ''),
  }))
  const [checked, setChecked] = useState<string[]>([])
  const mutation = useMutation({
    mutationFn: () => proposeFlow(toNewFlow(path, form, sha, locationOf)),
    onSuccess: (proposal) => onRecorded?.(proposal),
  })
  const refused =
    mutation.error instanceof FlowRefused
      ? mutation.error.errors
      : mutation.error
        ? ['The app could not be reached. Try again.']
        : []
  const errors = [...checked, ...refused]
  const done = mutation.data

  const submit = (event: FormEvent) => {
    event.preventDefault()
    const problems = formErrors(path, form)
    setChecked(problems)
    if (problems.length === 0) mutation.mutate()
  }

  const setNote = (i: number, note: string) =>
    setForm((f) => ({ ...f, notes: f.notes.map((n, j) => (j === i ? note : n)) }))

  return (
    <Dialog
      open
      onClose={onClose}
      title="Record this path"
      width="lg"
      footer={
        done ? (
          <Button variant="primary" onClick={onClose}>
            Close
          </Button>
        ) : (
          <>
            <Button onClick={onClose}>Cancel</Button>
            <Button
              variant="primary"
              type="submit"
              form={`${ids}-form`}
              disabled={mutation.isPending}
            >
              {mutation.isPending ? 'Recording...' : 'Record as a flow proposal'}
            </Button>
          </>
        )
      }
    >
      {done ? (
        <p className="flow-recorded" role="status">
          Recorded as proposal {done.id} for module {done.module}. Approve it in the overlay view to
          write it to the overlay.
        </p>
      ) : (
        <form id={`${ids}-form`} className="flow-record" onSubmit={submit} noValidate>
          <div className="flow-field">
            <label className="flow-field-label" htmlFor={`${ids}-title`}>
              Question
            </label>
            <input
              id={`${ids}-title`}
              value={form.title}
              maxLength={TITLE_MAX}
              placeholder="How is an experiment saved for an org?"
              aria-describedby={`${ids}-title-hint`}
              onChange={(e) => setForm((f) => ({ ...f, title: e.target.value }))}
            />
            <span id={`${ids}-title-hint`} className="flow-field-hint">
              The question the flow answers, as the overlay names it. {form.title.length}/
              {TITLE_MAX}
            </span>
          </div>
          <div className="flow-field">
            <label className="flow-field-label" htmlFor={`${ids}-module`}>
              Module
            </label>
            <input
              id={`${ids}-module`}
              value={form.module}
              aria-describedby={`${ids}-module-hint`}
              onChange={(e) => setForm((f) => ({ ...f, module: e.target.value }))}
            />
            <span id={`${ids}-module-hint`} className="flow-field-hint">
              Prefilled from the path&apos;s first file.
            </span>
          </div>
          <fieldset className="flow-field">
            <legend className="flow-field-label">Steps</legend>
            <ol className="flow-steps">
              {path.symbols.map((symbol, i) => {
                const note = form.notes[i] ?? ''
                return (
                  <li key={`${i}-${symbol}`} className="flow-field">
                    <label htmlFor={`${ids}-note-${i}`} className="flow-step-symbol" title={symbol}>
                      {i + 1}. {labelOf(symbol)}
                      {labelOf(symbol) !== shortSymbol(symbol) ? ` (${shortSymbol(symbol)})` : ''}
                    </label>
                    <textarea
                      id={`${ids}-note-${i}`}
                      value={note}
                      rows={2}
                      placeholder="What this step does in the flow (optional)"
                      onChange={(e) => setNote(i, e.target.value)}
                    />
                    <span
                      className={
                        note.trim().length > NOTE_MAX
                          ? 'flow-field-hint flow-field-over'
                          : 'flow-field-hint'
                      }
                    >
                      {note.trim().length}/{NOTE_MAX}
                    </span>
                  </li>
                )
              })}
            </ol>
          </fieldset>
          {errors.length > 0 && (
            <ul className="flow-errors" role="alert" aria-label="Why the flow was not recorded">
              {errors.map((error, i) => (
                <li key={i}>{error}</li>
              ))}
            </ul>
          )}
        </form>
      )}
    </Dialog>
  )
}
