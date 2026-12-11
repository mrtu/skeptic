import { apiClient } from '../../api/client'
import type { components } from '../../api/schema'
import { EditError } from '../edits'

type Schemas = components['schemas']
export type PendingEdit = Schemas['PendingEdit']
/**
 * The edit an event names (`refs.edit`), as the app's HistoryJson serves it beside the contract's fields (wave THR
 * review, T7-2): a pending edit changes no stored field, so only this says what an edit event did. Payload is
 * untrusted. Not yet in `contracts/openapi.yaml`: the coordinator adds it.
 */
export interface EventEdit {
  id: string
  kind: PendingEdit['kind']
  payload: PendingEdit['payload']
  origin: NonNullable<PendingEdit['origin']>
}
export type FindingEvent = Schemas['FindingEvent'] & { edit?: EventEdit }
export type FindingSnapshot = Schemas['FindingSnapshot']
export type Actor = Schemas['Actor']
export type ActorKind = Schemas['ActorKind']
export type EventOperation = Schemas['EventOperation']
export type Activity = Schemas['Activity']
export type ActivityItem = Schemas['ActivityItem']
export type ReviewRun = Schemas['ReviewRun']
export type RollbackPlan = Schemas['RollbackPlan']
export type RollbackStep = Schemas['RollbackStep']
export type RollbackApplied = Schemas['RollbackApplied']
export type Finding = Schemas['Finding']
export type Problem = Schemas['Problem']

/** Every actor kind and operation the contract knows, in the order the filters list them. */
export const ACTOR_KINDS: readonly ActorKind[] = [
  'USER',
  'ASK_JOB',
  'REVIEW_JOB',
  'EXPORT_JOB',
  'CARRY_JOB',
  'SYSTEM',
  'UNATTRIBUTED',
]

export const OPERATIONS: readonly EventOperation[] = [
  'CREATED',
  'MERGED',
  'REANCHORED',
  'CARRIED_FORWARD',
  'EDIT_MADE',
  'EDIT_UNDONE',
  'EDIT_REPLACED',
  'EXPORTED',
  'LAPSED',
  'ID_ASSIGNED',
  'DRAFT_DISCARDED',
  'MESSAGE_POSTED',
  'PROPOSAL_MADE',
  'PROPOSAL_ACCEPTED',
  'PROPOSAL_REJECTED',
  'PROPOSAL_LAPSED',
  'ROLLBACK_REQUESTED',
  'FILE_RESTORED',
  'CHANGED',
]

/** The code of a rollback whose plan moved since the preview (409): the problem carries the new plan. */
export const ROLLBACK_PLAN_CHANGED = 'ROLLBACK_PLAN_CHANGED'

function problemOf(error: unknown): Problem {
  return error !== null && typeof error === 'object' ? (error as Problem) : {}
}

function fail(response: Response, error: unknown, fallback: string): never {
  throw new EditError(response.status, problemOf(error), fallback)
}

/** A rollback refused because the finding changed since the preview, with the plan the app made instead. */
export class RollbackPlanChanged extends EditError {
  readonly plan: RollbackPlan

  constructor(problem: Problem, plan: RollbackPlan) {
    super(409, problem, 'The finding changed since the preview')
    this.name = 'RollbackPlanChanged'
    this.plan = plan
  }
}

/** A plan as the app sends it, or undefined for anything else (the problem's `plan` is the app's, but check it). */
function asPlan(value: unknown): RollbackPlan | undefined {
  if (value === null || typeof value !== 'object') return undefined
  const plan = value as Partial<RollbackPlan>
  return typeof plan.to === 'string' &&
    Array.isArray(plan.edits) &&
    Array.isArray(plan.approximations) &&
    typeof plan.planSha256 === 'string'
    ? (plan as RollbackPlan)
    : undefined
}

/** GET `/api/findings/{key}/events`: a page of the finding's history, newest first, older than `before`. */
export async function getFindingEvents(
  key: string,
  before: string | undefined,
  limit: number,
): Promise<FindingEvent[]> {
  const { data, error, response } = await apiClient.GET('/api/findings/{key}/events', {
    params: { path: { key }, query: { limit, ...(before ? { before } : {}) } },
  })
  if (error !== undefined || !data) fail(response, error, "Could not load the finding's history")
  return data
}

export interface ActivityFilter {
  actor: readonly ActorKind[]
  operation: readonly EventOperation[]
}

/** GET `/api/prs/{n}/activity`: a page of the PR's time line, newest first, with the cursor of the next. */
export async function getActivity(
  pr: number,
  filter: ActivityFilter,
  before: string | undefined,
  limit: number,
): Promise<Activity> {
  const { data, error, response } = await apiClient.GET('/api/prs/{n}/activity', {
    params: {
      path: { n: pr },
      query: {
        limit,
        ...(before ? { before } : {}),
        ...(filter.actor.length > 0 ? { actor: [...filter.actor] } : {}),
        ...(filter.operation.length > 0 ? { operation: [...filter.operation] } : {}),
      },
    },
  })
  if (error !== undefined || !data) fail(response, error, "Could not load the PR's activity")
  return data
}

/** POST `/api/findings/{key}/rollback` `{to, preview: true}`: the plan, nothing changed (200). */
export async function previewRollback(key: string, to: string): Promise<RollbackPlan> {
  const { data, error, response } = await apiClient.POST('/api/findings/{key}/rollback', {
    params: { path: { key } },
    body: { to, preview: true },
  })
  const plan = response.status === 200 ? asPlan(data) : undefined
  if (error !== undefined || !plan) fail(response, error, 'Could not plan the rollback')
  return plan
}

/**
 * POST `/api/findings/{key}/rollback` `{to, planSha256}`: the plan's edits, created pending with origin ROLLBACK
 * (201). A plan that moved since the preview throws {@link RollbackPlanChanged} with the new plan.
 */
export async function applyRollback(
  key: string,
  to: string,
  planSha256: string,
): Promise<RollbackApplied> {
  const { data, error, response } = await apiClient.POST('/api/findings/{key}/rollback', {
    params: { path: { key } },
    body: { to, planSha256 },
  })
  if (error !== undefined) {
    const problem = problemOf(error)
    const plan = asPlan((error as { plan?: unknown } | undefined)?.plan)
    if (response.status === 409 && problem.code === ROLLBACK_PLAN_CHANGED && plan) {
      throw new RollbackPlanChanged(problem, plan)
    }
    fail(response, error, 'The rollback was not requested')
  }
  if (response.status !== 201 || !data || !('event' in data)) {
    fail(response, undefined, 'The rollback was not requested')
  }
  return data
}
