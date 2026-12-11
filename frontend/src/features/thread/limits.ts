/** Limits from `contracts/openapi.yaml` (`NewThreadMessage`, `RejectFindingProposal`), in code points. */
export const TEXT_MAX = 4000
export const CONTEXT_MAX = 16000
export const REJECT_REASON_MAX = 1000

/** Code points, as the app counts them: an emoji is one, not two UTF-16 units. */
export function codePoints(text: string): number {
  return [...text].length
}

/** The refusals of POST `/thread/messages` (409), each said in the app's own words. */
export type PostRefusal =
  'THREAD_FULL' | 'ASK_RUNNING' | 'ASK_QUEUE_FULL' | 'BUDGET_EXHAUSTED' | 'PREFLIGHT_NOT_PASSED'

export const POST_REFUSALS: Record<PostRefusal, string> = {
  THREAD_FULL: 'This thread has 200 messages and is read-only.',
  ASK_RUNNING: 'The agent is already replying on this finding. Send again once it has answered.',
  ASK_QUEUE_FULL:
    'Three replies are already queued or running on this PR. Send again once one has ended.',
  BUDGET_EXHAUSTED:
    "Nothing remains under this PR head's cost cap, so the agent cannot reply. Post a note instead.",
  PREFLIGHT_NOT_PASSED:
    'The pre-flight check has not passed, so the agent cannot run. Run it from the jobs page, then send again.',
}

export function isPostRefusal(code: string | undefined): code is PostRefusal {
  return code !== undefined && code in POST_REFUSALS
}

function over(n: number): string {
  return `${n} ${n === 1 ? 'character' : 'characters'}`
}

/** What is wrong with a message before it is sent, or nothing. */
export function messageProblems(text: string, context: string | undefined): string[] {
  const problems: string[] = []
  if (text.trim() === '') problems.push('Write a message first.')
  const n = codePoints(text)
  if (n > TEXT_MAX) problems.push(`The message is ${over(n - TEXT_MAX)} over ${TEXT_MAX}.`)
  if (context !== undefined) {
    const c = codePoints(context)
    if (c > CONTEXT_MAX)
      problems.push(`The context is ${over(c - CONTEXT_MAX)} over ${CONTEXT_MAX}.`)
  }
  return problems
}
