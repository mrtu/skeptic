import { apiClient } from '../../api/client'
import type { TraceRow } from './trace'

/** The most of a step's input or result shown (UX §4): plain text in a `<pre>`. */
export const STEP_DETAIL_BYTES = 4096

/** Bytes read from the trace for one line: enough for a whole stream event in nearly every case. */
const READ_BYTES = 262_144

export interface Capped {
  text: string
  cut: boolean
}

/** The text cut to `max` UTF-8 bytes, never in the middle of a character. */
export function capBytes(text: string, max = STEP_DETAIL_BYTES): Capped {
  const bytes = new TextEncoder().encode(text)
  if (bytes.length <= max) return { text, cut: false }
  let end = max
  // Back off continuation bytes (10xxxxxx) so the cut falls between characters
  while (end > 0 && (bytes[end] & 0xc0) === 0x80) end--
  return { text: new TextDecoder().decode(bytes.slice(0, end)), cut: true }
}

/** The trace line that starts at `offset`, or undefined when the app has none (or serves no trace). */
export async function readTraceLine(job: string, offset: number): Promise<string | undefined> {
  const { data, error } = await apiClient.GET('/api/jobs/{id}/trace', {
    params: { path: { id: job }, query: { fromByte: offset, maxBytes: READ_BYTES } },
  })
  if (error || !data) return undefined
  return (data.lines.find((l) => l.byteOffset === offset) ?? data.lines[0])?.text
}

type Block = Record<string, unknown>

function contentOf(line: string): Block[] | undefined {
  try {
    const event = JSON.parse(line) as { message?: { content?: unknown } }
    const content = event?.message?.content
    return Array.isArray(content) ? (content as Block[]) : undefined
  } catch {
    return undefined
  }
}

function textOf(value: unknown): string {
  if (typeof value === 'string') return value
  if (Array.isArray(value)) {
    return value
      .map((part) =>
        part && typeof part === 'object' && (part as Block).type === 'text'
          ? String((part as Block).text ?? '')
          : '',
      )
      .filter(Boolean)
      .join('\n')
  }
  return value === undefined ? '' : JSON.stringify(value, null, 2)
}

/**
 * What a trace line holds for a step, as plain text: the tool's name and input, its result, or the assistant's
 * text. Only that block: never thinking blocks or anything else on the line (UX §4). Undefined when the line
 * doesn't parse or holds no such block.
 */
export function stepText(
  line: string,
  part: 'input' | 'result' | 'text',
  toolUseId?: string,
): string | undefined {
  const content = contentOf(line)
  if (!content) return undefined
  if (part === 'text') {
    const text = content
      .filter((b) => b.type === 'text')
      .map((b) => String(b.text ?? ''))
      .join('\n')
    return text || undefined
  }
  if (part === 'input') {
    const block = content.find(
      (b) => b.type === 'tool_use' && (toolUseId === undefined || b.id === toolUseId),
    )
    return block ? JSON.stringify({ tool: block.name, input: block.input }, null, 2) : undefined
  }
  const block = content.find(
    (b) => b.type === 'tool_result' && (toolUseId === undefined || b.tool_use_id === toolUseId),
  )
  return block ? textOf(block.content) || '(empty result)' : undefined
}

export interface StepDetail {
  input?: Capped
  result?: Capped
  text?: Capped
}

/** A step's full input and result, or its text, read from the trace on demand. */
export async function loadStepDetail(job: string, row: TraceRow): Promise<StepDetail> {
  const detail: StepDetail = {}
  if (row.kind === 'TEXT') {
    const line =
      row.traceOffset !== undefined ? await readTraceLine(job, row.traceOffset) : undefined
    const text = line ? stepText(line, 'text') : undefined
    if (text) detail.text = capBytes(text)
    return detail
  }
  const [useLine, resultLine] = await Promise.all([
    row.traceOffset !== undefined ? readTraceLine(job, row.traceOffset) : undefined,
    row.resultOffset !== undefined ? readTraceLine(job, row.resultOffset) : undefined,
  ])
  const input = useLine ? stepText(useLine, 'input', row.toolUseId) : undefined
  const result = resultLine ? stepText(resultLine, 'result', row.toolUseId) : undefined
  if (input) detail.input = capBytes(input)
  if (result) detail.result = capBytes(result)
  return detail
}
