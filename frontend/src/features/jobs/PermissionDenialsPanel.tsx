interface PermissionDenial {
  tool?: string
  input?: string
  flagged?: boolean
}

interface PermissionDenialsPanelProps {
  denials: PermissionDenial[]
}

export function PermissionDenialsPanel({ denials }: PermissionDenialsPanelProps) {
  if (!denials || denials.length === 0) {
    return (
      <div style={{ padding: '1rem', background: '#f5f5f5', borderRadius: '4px' }}>
        No permission denials
      </div>
    )
  }

  return (
    <div>
      <table style={{ width: '100%', borderCollapse: 'collapse' }}>
        <thead>
          <tr style={{ borderBottom: '2px solid #ccc', textAlign: 'left' }}>
            <th style={{ padding: '0.5rem' }}>Tool</th>
            <th style={{ padding: '0.5rem' }}>Input</th>
            <th style={{ padding: '0.5rem' }}>Flagged</th>
          </tr>
        </thead>
        <tbody>
          {denials.map((denial, idx) => (
            <tr key={idx} style={{ borderBottom: '1px solid #eee' }}>
              <td style={{ padding: '0.5rem', fontFamily: 'monospace' }}>{denial.tool || '-'}</td>
              <td
                style={{
                  padding: '0.5rem',
                  fontFamily: 'monospace',
                  fontSize: '0.875rem',
                  maxWidth: '500px',
                  overflow: 'hidden',
                  textOverflow: 'ellipsis',
                  whiteSpace: 'nowrap',
                }}
              >
                {denial.input || '-'}
              </td>
              <td style={{ padding: '0.5rem' }}>
                {denial.flagged ? (
                  <span
                    style={{
                      background: '#dc3545',
                      color: 'white',
                      padding: '0.25rem 0.5rem',
                      borderRadius: '4px',
                      fontSize: '0.75rem',
                      fontWeight: 'bold',
                    }}
                  >
                    YES
                  </span>
                ) : (
                  <span
                    style={{
                      background: '#6c757d',
                      color: 'white',
                      padding: '0.25rem 0.5rem',
                      borderRadius: '4px',
                      fontSize: '0.75rem',
                      fontWeight: 'bold',
                    }}
                  >
                    NO
                  </span>
                )}
              </td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  )
}
