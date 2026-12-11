import { apiClient } from '../../api/client'
import type { components } from '../../api/schema'
import { EditError } from '../edits'

type Schemas = components['schemas']
export type Thread = Schemas['Thread']
export type ThreadMessage = Schemas['ThreadMessage']
export type NewThreadMessage = Schemas['NewThreadMessage']
export type PendingEdit = Schemas['PendingEdit']
export type ClosedEdit = Schemas['ClosedEdit']
export type Finding = Schemas['Finding']
export type Anchor = Schemas['Anchor']
export type Job = Schemas['Job']
export type Problem = Schemas['Problem']

function fail(response: Response, error: unknown, fallback: string): never {
  throw new EditError(
    response.status,
    error !== null && typeof error === 'object' ? (error as Problem) : {},
    fallback,
  )
}

/** GET `/api/findings/{key}/thread`: the conversation, the proposals waiting and the reply running. */
export async function getThread(key: string): Promise<Thread> {
  const { data, error, response } = await apiClient.GET('/api/findings/{key}/thread', {
    params: { path: { key } },
  })
  if (error !== undefined || !data) fail(response, error, 'Could not load the thread')
  return data
}

export interface Posted {
  message: ThreadMessage
  job?: Job
}

/** POST `/api/findings/{key}/thread/messages`: Send (`ask: true`) or Note (`ask: false`). */
export async function postMessage(key: string, body: NewThreadMessage): Promise<Posted> {
  const { data, error, response } = await apiClient.POST('/api/findings/{key}/thread/messages', {
    params: { path: { key } },
    body,
  })
  if (error !== undefined || !data) fail(response, error, 'The message was not posted')
  return data
}

/** POST `/api/edits/{id}/accept`: the proposal becomes the user's pending edit. */
export async function acceptProposal(id: string, confirmStale: boolean): Promise<PendingEdit> {
  const { data, error, response } = await apiClient.POST('/api/edits/{id}/accept', {
    params: { path: { id } },
    body: { confirmStale },
  })
  if (error !== undefined || !data) fail(response, error, 'The proposal was not accepted')
  return data
}

/** POST `/api/edits/{id}/reject`, with the user's reason when they gave one. */
export async function rejectProposal(id: string, reason?: string): Promise<ClosedEdit> {
  const { data, error, response } = await apiClient.POST('/api/edits/{id}/reject', {
    params: { path: { id } },
    body: reason ? { reason } : {},
  })
  if (error !== undefined || !data) fail(response, error, 'The proposal was not rejected')
  return data
}

/** POST `/api/jobs/{id}/cancel`: stops the reply running. */
export async function cancelJob(id: string): Promise<Job> {
  const { data, error, response } = await apiClient.POST('/api/jobs/{id}/cancel', {
    params: { path: { id } },
  })
  if (error !== undefined || !data) fail(response, error, 'The reply was not cancelled')
  return data
}

/** The refusal code of a failed call, when the app sent one. */
export function problemCode(error: unknown): string | undefined {
  return error instanceof EditError && typeof error.problem.code === 'string'
    ? error.problem.code
    : undefined
}
