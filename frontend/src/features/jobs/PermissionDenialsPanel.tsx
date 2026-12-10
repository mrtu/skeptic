import { Badge, Tooltip } from '../../ui'

interface PermissionDenial {
  tool?: string
  input?: string
  flagged?: boolean
}

/** Calls the sandbox refused. Tool names and inputs come from the agent: text nodes only. */
export function PermissionDenialsPanel({ denials }: { denials: readonly PermissionDenial[] }) {
  if (denials.length === 0) {
    return <p className="sk-muted">No permission denials</p>
  }

  return (
    <table className="sk-table">
      <thead>
        <tr>
          <th scope="col">Tool</th>
          <th scope="col">Input</th>
          <th scope="col">Flagged</th>
        </tr>
      </thead>
      <tbody>
        {denials.map((denial, idx) => (
          <tr key={idx}>
            <td>
              <code>{denial.tool || '-'}</code>
            </td>
            <td className="sk-cell-code sk-cell-truncate">
              {denial.input ? (
                <Tooltip content={denial.input}>
                  <span tabIndex={0}>{denial.input}</span>
                </Tooltip>
              ) : (
                '-'
              )}
            </td>
            <td>
              {denial.flagged ? (
                <Badge tone="danger" tooltip="Looks like an attempt to leave the sandbox">
                  Yes
                </Badge>
              ) : (
                <Badge tone="neutral">No</Badge>
              )}
            </td>
          </tr>
        ))}
      </tbody>
    </table>
  )
}
