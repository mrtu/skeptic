import { EditError } from './api'

/** A failed call, as plain text. Problem text from the app is untrusted, so it is never parsed as markup. */
export function ErrorMessage({ error }: { error: Error | null | undefined }) {
  if (!error) return null
  const errors = error instanceof EditError ? error.errors : []
  return (
    <div role="alert" className="edits-error">
      <span>{error.message}</span>
      {errors.length > 0 && (
        <ul>
          {errors.map((e, i) => (
            <li key={i}>{e}</li>
          ))}
        </ul>
      )}
    </div>
  )
}
