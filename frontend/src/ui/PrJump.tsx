import { useNavigate } from '@tanstack/react-router'
import { useId, useState, type FormEvent, type Ref } from 'react'
import { Button } from './Button'
import { parsePrReference, useGithubUrl } from './links'

/**
 * The header's PR input (UX §1.1): a number, `#18315`, or the PR's GitHub URL, then Open. `/` focuses it. Only
 * opens the page: the input never starts a job.
 */
export function PrJump({ inputRef }: { inputRef?: Ref<HTMLInputElement> }) {
  const navigate = useNavigate()
  const githubUrl = useGithubUrl()
  const [value, setValue] = useState('')
  const [error, setError] = useState(false)
  const errorId = useId()

  const submit = (event: FormEvent) => {
    event.preventDefault()
    const pr = parsePrReference(value, githubUrl)
    if (pr === undefined) {
      setError(true)
      return
    }
    setError(false)
    setValue('')
    void navigate({ to: '/prs/$number', params: { number: String(pr) } })
  }

  return (
    <form className="sk-pr-jump" role="search" aria-label="Open a PR" onSubmit={submit}>
      <input
        ref={inputRef}
        type="text"
        inputMode="text"
        autoComplete="off"
        spellCheck={false}
        aria-label="PR number or GitHub URL"
        aria-invalid={error || undefined}
        aria-describedby={error ? errorId : undefined}
        placeholder="#18315 or URL"
        value={value}
        onChange={(event) => {
          setValue(event.target.value)
          setError(false)
        }}
        onKeyDown={(event) => {
          if (event.key === 'Escape') {
            setValue('')
            setError(false)
            event.currentTarget.blur()
          }
        }}
        className="sk-pr-jump-input"
      />
      <Button type="submit" size="sm">
        Open
      </Button>
      {error && (
        <span id={errorId} role="alert" className="sk-pr-jump-error">
          Enter a PR number or its GitHub URL
        </span>
      )}
    </form>
  )
}
