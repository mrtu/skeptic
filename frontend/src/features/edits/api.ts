import { apiClient } from '../../api/client'
import type { components } from '../../api/schema'

export type Finding = components['schemas']['Finding']
export type FindingEdit = components['schemas']['FindingEdit']
export type NewFinding = components['schemas']['NewFinding']
export type Job = components['schemas']['Job']
export type JobDetail = components['schemas']['JobDetail']
export type Problem = components['schemas']['Problem']
export type Severity = components['schemas']['Severity']
export type PendingEdit = components['schemas']['PendingEdit']
export type ClosedEdit = components['schemas']['ClosedEdit']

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
  const { data, error, response } = await apiClient.PATCH('/api/findings/{key}', {
    params: { path: { key } },
    body: edit,
  })
  if (error !== undefined || !data) fail(response, error, 'The edit was not saved')
  return data
}

/** POST `/api/prs/{n}/findings`: a human finding, pending until export. */
export async function addFinding(pr: number, finding: NewFinding): Promise<Finding> {
  const { data, error, response } = await apiClient.POST('/api/prs/{n}/findings', {
    params: { path: { n: pr } },
    body: finding,
  })
  if (error !== undefined || !data) fail(response, error, 'The finding was not added')
  return data
}

/** POST `/api/prs/{n}/export`: enqueues an export job that writes the pending edits into the review file. */
export async function exportPr(pr: number): Promise<Job> {
  const { data, error, response } = await apiClient.POST('/api/prs/{n}/export', {
    params: { path: { n: pr } },
  })
  if (error !== undefined || !data) fail(response, error, 'The export was not started')
  return data
}

/**
 * GET `/api/prs/{n}/closed-edits`: the PR's edits that are no longer pending, the most recently closed first. With
 * `lapsed`, only those an export closed because the file had closed their finding (F17-3).
 */
export async function listClosedEdits(
  pr: number,
  options: { lapsed?: boolean } = {},
): Promise<ClosedEdit[]> {
  const { data, error, response } = await apiClient.GET('/api/prs/{n}/closed-edits', {
    params: { path: { n: pr }, query: options.lapsed ? { lapsed: true } : {} },
  })
  if (error !== undefined || !data) fail(response, error, 'Could not load the closed edits')
  return data
}

/** POST `/api/edits/{id}/undo`: undoes a pending edit. */
export async function undoEdit(id: string): Promise<PendingEdit> {
  const { data, error, response } = await apiClient.POST('/api/edits/{id}/undo', {
    params: { path: { id } },
  })
  if (error !== undefined || !data) fail(response, error, 'The edit was not undone')
  return data
}

/** POST `/api/jobs/{id}/dismiss`: ends a stopped job for good, so it can no longer be resumed (F13-5). */
export async function dismissJob(id: string): Promise<Job> {
  const { data, error, response } = await apiClient.POST('/api/jobs/{id}/dismiss', {
    params: { path: { id } },
  })
  if (error !== undefined || !data) fail(response, error, 'The job was not dismissed')
  return data
}

/** GET `/api/jobs/{id}`, to follow an export job to its end. */
export async function getJob(id: string): Promise<JobDetail> {
  const { data, error, response } = await apiClient.GET('/api/jobs/{id}', {
    params: { path: { id } },
  })
  if (error !== undefined || !data) fail(response, error, 'Could not load the export job')
  return data
}
