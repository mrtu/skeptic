import { useQuery } from '@tanstack/react-query'
import { useState } from 'react'
import { apiClient } from '../../api/client'
import { Button } from '../../ui'
import { formatCount } from './format'

const PAGE = 65536

const THINKING = new Set(['thinking', 'redacted_thinking'])

/** A trace line with its thinking blocks' text left out (UX §4: thinking is never shown). Other lines as they are. */
export function withoutThinking(line: string): string {
  let event: { message?: { content?: unknown } }
  try {
    event = JSON.parse(line) as typeof event
  } catch {
    return line
  }
  const content = event?.message?.content
  if (
    !Array.isArray(content) ||
    !content.some((b) => THINKING.has((b as { type?: string })?.type ?? ''))
  ) {
    return line
  }
  return JSON.stringify({
    ...event,
    message: {
      ...event.message,
      content: content.map((b) =>
        THINKING.has((b as { type?: string })?.type ?? '')
          ? { type: (b as { type: string }).type, omitted: true }
          : b,
      ),
    },
  })
}

/**
 * The raw stream-json trace, a page at a time, as text with thinking left out. It quotes PR code and comments, so
 * it is never parsed into markup.
 */
export function TraceViewer({ jobId }: { jobId: string }) {
  const [fromByte, setFromByte] = useState(0)
  const trace = useQuery({
    queryKey: ['trace', jobId, fromByte],
    queryFn: async () => {
      const { data, error, response } = await apiClient.GET('/api/jobs/{id}/trace', {
        params: { path: { id: jobId }, query: { fromByte, maxBytes: PAGE } },
      })
      if (response.status === 404) return null
      if (error || !data) throw new Error('Could not load the trace')
      return data
    },
  })

  if (trace.isLoading) return <p className="sk-loading">Loading the trace...</p>
  if (trace.isError) return <p role="alert">{trace.error.message}</p>
  const data = trace.data
  if (!data) return <p className="sk-muted">This job has no trace the app serves.</p>

  return (
    <div className="sk-raw-trace">
      <div className="sk-raw-trace-bar">
        <span className="sk-num sk-muted">
          Bytes {formatCount(data.fromByte)} to {formatCount(data.toByte)} of{' '}
          {formatCount(data.totalBytes)}
        </span>
        <Button
          size="sm"
          icon="arrow-left"
          onClick={() => setFromByte(Math.max(0, fromByte - PAGE))}
          disabled={fromByte === 0}
        >
          Previous
        </Button>
        <Button
          size="sm"
          trailingIcon="arrow-right"
          onClick={() => setFromByte(data.toByte)}
          disabled={data.toByte >= data.totalBytes}
        >
          Next
        </Button>
      </div>
      <pre className="sk-trace-pre sk-raw-trace-lines">
        {data.lines
          .map(
            (line) => `${String(line.byteOffset).padStart(8, ' ')}  ${withoutThinking(line.text)}`,
          )
          .join('\n')}
      </pre>
    </div>
  )
}
