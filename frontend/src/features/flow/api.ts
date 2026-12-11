import { apiClient } from '../../api/client'
import { CodeError } from '../code/api'
import type { Finding, GraphDiff, NewFlow, Proposal } from './types'

export { BUSY_TEXT, CodeError, fetchCallees, fetchCallers, fetchEntryPaths } from '../code/api'

function problemCode(error: unknown): string | undefined {
  if (error === null || typeof error !== 'object' || !('code' in error)) return undefined
  return typeof error.code === 'string' ? error.code : undefined
}

/** Call graph edges the PR added and removed around `symbol` (DESIGN §9.4). */
export async function fetchGraphDiff(
  sha: string,
  base: string,
  symbol: string,
): Promise<GraphDiff> {
  const answer = await apiClient.GET('/api/code/{sha}/graph-diff', {
    params: { path: { sha }, query: { base, symbol } },
  })
  if (answer.error !== undefined || answer.data === undefined) {
    throw new CodeError(
      'Could not load the graph diff',
      answer.response.status,
      problemCode(answer.error),
    )
  }
  return answer.data
}

export async function fetchFindings(pr: number): Promise<Finding[]> {
  const { data, error } = await apiClient.GET('/api/prs/{n}/findings', {
    params: { path: { n: pr } },
  })
  if (error !== undefined || data === undefined) throw new Error('Could not load the findings')
  return data
}

/** A refused flow: the server's reasons, untrusted text shown as text. */
export class FlowRefused extends Error {
  readonly errors: string[]

  constructor(errors: string[]) {
    super('The flow was not recorded')
    this.name = 'FlowRefused'
    this.errors = errors
  }
}

/** Stores a path as an overlay flow proposal (DESIGN §10). A 400 throws its validation errors. */
export async function proposeFlow(flow: NewFlow): Promise<Proposal> {
  const { data, error, response } = await apiClient.POST('/api/overlay/flow', { body: flow })
  if (data !== undefined && error === undefined) return data
  const problem = (error ?? {}) as { errors?: unknown; detail?: unknown; title?: unknown }
  const errors = Array.isArray(problem.errors)
    ? problem.errors.filter((e): e is string => typeof e === 'string')
    : []
  if (errors.length === 0 && typeof problem.detail === 'string') errors.push(problem.detail)
  if (errors.length === 0) {
    errors.push(
      response.status === 403
        ? 'The app refused the request: reload the page and try again.'
        : `The app could not record the flow (${response.status}).`,
    )
  }
  throw new FlowRefused(errors)
}
