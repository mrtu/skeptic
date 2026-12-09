import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { apiClient } from '../../api/client'
import type { components } from '../../api/schema'
import { eventLabel } from './labels'

type JobEvent = components['schemas']['JobEvent']

interface TraceViewerProps {
  jobId: string
  events: JobEvent[]
}

export function TraceViewer({ jobId, events }: TraceViewerProps) {
  const [fromByte, setFromByte] = useState(0)
  const [expandedLines, setExpandedLines] = useState<Set<number>>(new Set())

  const { data: trace } = useQuery({
    queryKey: ['trace', jobId, fromByte],
    queryFn: async () => {
      const { data, error } = await apiClient.GET('/api/jobs/{id}/trace', {
        params: {
          path: { id: jobId },
          query: { fromByte, maxBytes: 65536 },
        },
      })
      if (error) throw new Error('Failed to load trace')
      return data
    },
  })

  const toggleLine = (byteOffset: number) => {
    setExpandedLines((prev) => {
      const next = new Set(prev)
      if (next.has(byteOffset)) {
        next.delete(byteOffset)
      } else {
        next.add(byteOffset)
      }
      return next
    })
  }

  const handlePrevPage = () => {
    if (!trace) return
    const newFromByte = Math.max(0, fromByte - 65536)
    setFromByte(newFromByte)
  }

  const handleNextPage = () => {
    if (!trace) return
    setFromByte(trace.toByte)
  }

  if (!trace) {
    return <div>Loading trace...</div>
  }

  return (
    <div>
      <div style={{ marginBottom: '1rem', display: 'flex', justifyContent: 'space-between' }}>
        <div>
          Showing bytes {trace.fromByte.toLocaleString()} to {trace.toByte.toLocaleString()} of{' '}
          {trace.totalBytes.toLocaleString()}
        </div>
        <div style={{ display: 'flex', gap: '0.5rem' }}>
          <button
            onClick={handlePrevPage}
            disabled={fromByte === 0}
            style={{
              padding: '0.25rem 0.5rem',
              background: fromByte === 0 ? '#ccc' : '#007bff',
              color: 'white',
              border: 'none',
              borderRadius: '4px',
              cursor: fromByte === 0 ? 'not-allowed' : 'pointer',
            }}
          >
            ← Previous
          </button>
          <button
            onClick={handleNextPage}
            disabled={trace.toByte >= trace.totalBytes}
            style={{
              padding: '0.25rem 0.5rem',
              background: trace.toByte >= trace.totalBytes ? '#ccc' : '#007bff',
              color: 'white',
              border: 'none',
              borderRadius: '4px',
              cursor: trace.toByte >= trace.totalBytes ? 'not-allowed' : 'pointer',
            }}
          >
            Next →
          </button>
        </div>
      </div>

      {events.length > 0 && (
        <div style={{ marginBottom: '1rem' }}>
          <h3>Recent Events</h3>
          <div
            style={{
              maxHeight: '200px',
              overflowY: 'auto',
              border: '1px solid #ccc',
              borderRadius: '4px',
              padding: '0.5rem',
            }}
          >
            {events.map((event, idx) => (
              <div
                key={idx}
                style={{
                  padding: '0.25rem',
                  borderBottom: idx < events.length - 1 ? '1px solid #eee' : 'none',
                  fontSize: '0.875rem',
                }}
              >
                <span style={{ fontWeight: 'bold', marginRight: '0.5rem' }} title={event.type}>
                  {eventLabel(event.type)}
                </span>
                <span>{event.summary}</span>
              </div>
            ))}
          </div>
        </div>
      )}

      <div
        style={{
          fontFamily: 'monospace',
          fontSize: '0.75rem',
          background: '#f5f5f5',
          padding: '1rem',
          borderRadius: '4px',
          maxHeight: '600px',
          overflowY: 'auto',
        }}
      >
        {trace.lines.map((line) => {
          const isExpanded = expandedLines.has(line.byteOffset)
          const isToolUse = line.text.includes('"type":"tool_use"')
          const isToolResult = line.text.includes('"type":"tool_result"')

          let parsed: any = null
          try {
            parsed = JSON.parse(line.text)
          } catch {
            // Not JSON, render as-is
          }

          if (parsed && (isToolUse || isToolResult)) {
            return (
              <div
                key={line.byteOffset}
                style={{
                  marginBottom: '0.5rem',
                  padding: '0.5rem',
                  background: 'white',
                  border: '1px solid #ccc',
                  borderRadius: '4px',
                }}
              >
                <div
                  onClick={() => toggleLine(line.byteOffset)}
                  style={{ cursor: 'pointer', fontWeight: 'bold', marginBottom: '0.25rem' }}
                >
                  {isExpanded ? '▼' : '▶'} {parsed.type}
                  {parsed.name && <span style={{ marginLeft: '0.5rem' }}>({parsed.name})</span>}
                </div>
                {isExpanded && (
                  <pre
                    style={{
                      margin: 0,
                      whiteSpace: 'pre-wrap',
                      wordBreak: 'break-all',
                      fontSize: '0.75rem',
                    }}
                  >
                    {JSON.stringify(parsed, null, 2)}
                  </pre>
                )}
              </div>
            )
          }

          return (
            <div key={line.byteOffset} style={{ marginBottom: '0.25rem' }}>
              <span style={{ color: '#6c757d', marginRight: '1rem' }}>
                {line.byteOffset.toString().padStart(8, '0')}
              </span>
              <span style={{ whiteSpace: 'pre-wrap', wordBreak: 'break-all' }}>{line.text}</span>
            </div>
          )
        })}
      </div>
    </div>
  )
}
