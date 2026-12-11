import { useId, useState, type FormEvent, type Ref } from 'react'
import { parsePrReference, useGithubUrl } from '../../ui'
import { SyncButtons, usePrSync } from './AddPrSync'

/**
 * The queue's "Add PR" box (UX-12): a number, `#18315` or the PR's GitHub URL, then "Sync and review" or "Sync
 * only", for a PR the queue does not list yet. Both sync first, the review asks for its options and confirm, and the
 * page moves to the PR once it is synced. `a` on the queue focuses it.
 */
export function AddPrBox({
  inputRef,
  onSynced,
}: {
  inputRef?: Ref<HTMLInputElement>
  onSynced: (pr: number) => void
}) {
  const githubUrl = useGithubUrl()
  const flow = usePrSync(onSynced)
  const [value, setValue] = useState('')
  const [invalid, setInvalid] = useState(false)
  const errorId = useId()

  const start = (intent: 'review' | 'sync') => {
    const pr = parsePrReference(value, githubUrl)
    if (pr === undefined) {
      setInvalid(true)
      return
    }
    setInvalid(false)
    flow.start(pr, intent)
  }

  const submit = (event: FormEvent) => {
    event.preventDefault()
    if (!flow.busy) start('review')
  }

  return (
    <>
      <form className="sk-pr-jump" aria-label="Add PR" onSubmit={submit}>
        <input
          ref={inputRef}
          type="text"
          autoComplete="off"
          spellCheck={false}
          aria-label="PR to add: number or GitHub URL"
          aria-invalid={invalid || undefined}
          aria-describedby={invalid ? errorId : undefined}
          placeholder="Add PR: #18315 or URL"
          value={value}
          onChange={(event) => {
            setValue(event.target.value)
            setInvalid(false)
          }}
          onKeyDown={(event) => {
            if (event.key === 'Escape') {
              setValue('')
              setInvalid(false)
              event.currentTarget.blur()
            }
          }}
          className="sk-pr-jump-input"
        />
        <SyncButtons size="sm" submit disabled={flow.busy} onStart={start} />
        {invalid && (
          <span id={errorId} role="alert" className="sk-pr-jump-error">
            Not a PR: enter its number or its GitHub URL
          </span>
        )}
      </form>
      {flow.view}
    </>
  )
}
