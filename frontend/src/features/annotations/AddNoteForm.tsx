import { useQueryClient } from '@tanstack/react-query'
import { useId, useRef, useState, type FormEvent } from 'react'
import { Button, Icon, IconButton } from '../../ui'
import { shortSymbol } from '../code/symbols'
import { revealInvisible } from '../review/markdown'
import {
  NOTE_KIND_WORDS,
  NOTE_KINDS,
  NOTE_TEXT_MAX,
  NoteRefused,
  noteErrors,
  noteSide,
  useAddGraphNote,
  useNoteScope,
  useUserNotes,
  type NoteKind,
  type NoteTarget,
} from './notes'

export interface AddNoteFormProps {
  /** The commit the target was seen at: its side is the PR's head or merge-base. */
  sha: string
  target: NoteTarget
  /** Closes the form: after a save (with the new note's id) or on Cancel. */
  onDone: (saved?: string) => void
  /** The PR, when the host knows it. Else the surface's scope, else the page's address. */
  pr?: number
}

/** What the note is on, in words: "ExperimentService.save" or "ExperimentService.save → OrgGuard.require". */
export function noteTargetText(target: NoteTarget): string {
  return 'symbol' in target
    ? shortSymbol(target.symbol)
    : `${shortSymbol(target.caller)} → ${shortSymbol(target.callee)}`
}

/**
 * "Add a note" (Q6): a condition, a guard, an effect or a plain note on a method or on one call, written by the user.
 * One line, at most 300 characters. The app checks the method or call is in the index at that commit and says what to
 * fix when it is not, and every annotation of the PR is read again once it is saved, so the diff, the code screen and
 * the Flow view all show it. The text is the user's own: never marked as the agent's.
 */
export function AddNoteForm({ sha, target, onDone, pr: given }: AddNoteFormProps) {
  const scope = useNoteScope()
  const pr = given ?? scope?.pr
  const client = useQueryClient()
  const add = useAddGraphNote(pr ?? 0)
  const [kind, setKind] = useState<NoteKind>('CONDITION')
  const [text, setText] = useState('')
  const [tried, setTried] = useState(false)
  const sending = useRef(false)
  const id = useId()
  const what = noteTargetText(target)

  if (pr === undefined) {
    return (
      <p className="ann-note-form-off" role="status">
        Notes belong to a PR: open this code from a PR to add one.
      </p>
    )
  }

  const local = noteErrors(text)
  const length = [...text.trim()].length
  const refused =
    add.error instanceof NoteRefused ? add.error.errors : add.error ? [add.error.message] : []
  const shown = tried ? [...local, ...refused] : refused

  const submit = (event: FormEvent) => {
    event.preventDefault()
    setTried(true)
    // One note per press: a second submit before the first is answered (a double click) sends nothing
    if (local.length > 0 || add.isPending || sending.current) return
    sending.current = true
    const { commit, side } = noteSide(client, pr, sha)
    add.mutate(
      { commit, side, target, note: kind, text: text.trim() },
      {
        onSuccess: (note) => onDone(note.id),
        onSettled: () => {
          sending.current = false
        },
      },
    )
  }

  return (
    <form
      className="ann-note-form"
      aria-label={`Add a note on ${what}`}
      onSubmit={submit}
      onKeyDown={(e) => {
        if (e.key === 'Escape') {
          e.stopPropagation()
          onDone()
        }
      }}
    >
      <p className="ann-note-form-target">
        <Icon name="workflow" size={12} />
        <span>{'symbol' in target ? 'On the method' : 'On the call'}</span>
        <code title={'symbol' in target ? target.symbol : `${target.caller} → ${target.callee}`}>
          {revealInvisible(what)}
        </code>
        {'line' in target && target.line !== undefined && (
          <span className="ann-note-form-line">line {target.line}</span>
        )}
      </p>
      <div className="ann-note-form-row">
        <label className="ann-note-form-kind">
          <span className="sk-visually-hidden">Kind of note</span>
          <select value={kind} onChange={(e) => setKind(e.target.value as NoteKind)}>
            {NOTE_KINDS.map((k) => (
              <option key={k} value={k}>
                {NOTE_KIND_WORDS[k]}
              </option>
            ))}
          </select>
        </label>
        <label className="ann-note-form-text">
          <span className="sk-visually-hidden">Note</span>
          <input
            type="text"
            value={text}
            // A line of text: no Enter in it, and a pasted line break shows as an error, never sent
            maxLength={NOTE_TEXT_MAX * 2}
            placeholder={kind === 'CONDITION' ? 'when x is true' : 'one line, as a reader needs it'}
            aria-invalid={tried && local.length > 0}
            aria-describedby={`${id}-count`}
            autoFocus
            onChange={(e) => setText(e.target.value)}
          />
        </label>
      </div>
      <div className="ann-note-form-foot">
        <span
          id={`${id}-count`}
          className={`ann-note-form-count${length > NOTE_TEXT_MAX ? ' ann-note-form-over' : ''}`}
        >
          {length} / {NOTE_TEXT_MAX}
        </span>
        <span className="ann-note-form-spacer" />
        <Button size="sm" variant="invisible" onClick={() => onDone()}>
          Cancel
        </Button>
        <Button size="sm" variant="primary" type="submit" disabled={add.isPending}>
          {add.isPending ? 'Saving…' : 'Save note'}
        </Button>
      </div>
      {shown.length > 0 && (
        <ul className="ann-note-form-errors" role="alert">
          {shown.map((e, i) => (
            <li key={i}>{revealInvisible(e)}</li>
          ))}
        </ul>
      )}
    </form>
  )
}

/**
 * The "Add a note" button and, once pressed, its form in place. After a save it says so until the next note. Shown
 * only where notes can be written: in a PR's scope.
 */
export function AddNote({
  sha,
  target,
  pr: given,
  compact,
  open: initiallyOpen = false,
}: {
  sha: string
  target: NoteTarget
  pr?: number
  /** An icon button in a dense row. */
  compact?: boolean
  /** Opens with the form showing (the context menu's "Add a note"). */
  open?: boolean
}) {
  const scope = useNoteScope()
  const pr = given ?? scope?.pr
  const offered = useUserNotes()
  const [open, setOpen] = useState(initiallyOpen)
  const [saved, setSaved] = useState(false)
  if (pr === undefined || !offered) return null
  if (open) {
    return (
      <AddNoteForm
        sha={sha}
        target={target}
        pr={pr}
        onDone={(note) => {
          setOpen(false)
          setSaved(note !== undefined)
        }}
      />
    )
  }
  const label = `Add a note on ${noteTargetText(target)}`
  const start = () => {
    setSaved(false)
    setOpen(true)
  }
  return (
    <span className="ann-add-note">
      {compact ? (
        <IconButton
          icon="plus"
          size="sm"
          label={label}
          className="ann-add-note-button"
          onClick={start}
        />
      ) : (
        <Button
          size="sm"
          icon="plus"
          className="ann-add-note-button"
          aria-label={label}
          onClick={start}
        >
          Add a note
        </Button>
      )}
      {saved && (
        <span className="ann-add-note-saved" role="status">
          Note saved
        </span>
      )}
    </span>
  )
}
