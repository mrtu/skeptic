import { apiClient } from '../../api/client'
import type { components } from '../../api/schema'
import { withSession } from './session'

export type Finding = components['schemas']['Finding']
export type FindingEdit = components['schemas']['FindingEdit']
export type NewFinding = components['schemas']['NewFinding']
export type Job = components['schemas']['Job']
export type Problem = components['schemas']['Problem']
export type Severity = components['schemas']['Severity']
export type PendingEdit = components['schemas']['PendingEdit']

export const SEVERITIES: readonly Severity[] = ['BLOCKER', 'WARNING', 'SUGGESTION', 'NIT']

/** A failed call, with the RFC 9457 problem the app sent when there was one. Its text is untrusted. */
export class EditError extends Error {
  readonly status: number
  readonly problem: Problem

  constructor(status: number, problem: Problem, fallback: string) {
    super(problem.detail || problem.title || fallback)
    this.name = 'EditError'
    this.status = status
    this.problem = problem
  }

  /** Not allowed in the current state, for example an export of a lint-failing review file. */
  get conflict(): boolean {
    return this.status === 409
  }

  get errors(): string[] {
    return Array.isArray(this.problem.errors)
      ? this.problem.errors.filter((e) => typeof e === 'string')
      : []
  }
}

function toProblem(error: unknown): Problem {
  return error !== null && typeof error === 'object' ? (error as Problem) : {}
}

function fail(response: Response, error: unknown, fallback: string): never {
  throw new EditError(response.status, toProblem(error), fallback)
}

/** PATCH `/api/findings/{key}`: one action, stored as a pending edit until export. */
export async function editFinding(key: string, edit: FindingEdit): Promise<Finding> {
  const { data, error, response } = await withSession((headers) =>
    apiClient.PATCH('/api/findings/{key}', {
      params: { path: { key } },
      body: edit,
      headers,
    }),
  )
  if (error !== undefined || !data) fail(response, error, 'The edit was not saved')
  return data
}

/** POST `/api/prs/{n}/findings`: a human finding, pending until export. */
export async function addFinding(pr: number, finding: NewFinding): Promise<Finding> {
  const { data, error, response } = await withSession((headers) =>
    apiClient.POST('/api/prs/{n}/findings', {
      params: { path: { n: pr } },
      body: finding,
      headers,
    }),
  )
  if (error !== undefined || !data) fail(response, error, 'The finding was not added')
  return data
}

/** POST `/api/prs/{n}/export`: enqueues an export job that writes the pending edits into the review file. */
export async function exportPr(pr: number): Promise<Job> {
  const { data, error, response } = await withSession((headers) =>
    apiClient.POST('/api/prs/{n}/export', {
      params: { path: { n: pr } },
      headers,
    }),
  )
  if (error !== undefined || !data) fail(response, error, 'The export was not started')
  return data
}

/** GET `/api/jobs/{id}`, to follow an export job to its end. */
export async function getJob(id: string): Promise<Job> {
  const { data, error, response } = await apiClient.GET('/api/jobs/{id}', {
    params: { path: { id } },
  })
  if (error !== undefined || !data) fail(response, error, 'Could not load the export job')
  return data
}
