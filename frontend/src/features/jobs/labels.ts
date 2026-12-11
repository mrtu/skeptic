/**
 * What the codes at the start of a job's error mean, for the Jobs screen. The error itself quotes files and tools
 * and stays a text node: these are the app's own sentences beside it.
 */
const REASON_LABELS: Record<string, string> = {
  DISMISSED: 'Dismissed: the job had stopped and can no longer be resumed.',
  REVIEW_FILE_CHANGED:
    'The review file changed since this review read it, so its resume stopped before claude ran and nothing was spent. Start a new review.',
  PROMOTED_FILE_CHANGED:
    'The review file changed after this review promoted it, so its findings were not merged. Settled when Skeptic started.',
  MERGED_AT_START:
    'The review file this review promoted was merged when Skeptic next started, so the review succeeded.',
  REVIEW_RESUMABLE:
    'A review of the PR can still be resumed, and an export now would make it conflict: resume it, start a new review, or dismiss it.',
  LINTER_REJECTS_HUMAN_PASS:
    'The linter rejects the human pass log entry an export writes, so the edits stay pending.',
  PROMOTION_CONFLICT: 'The review file changed while the review ran, so its file was not promoted.',
  // FIX-22: named INDEX_BUSY before, which the code API now keeps for a busy read pool
  INDEX_RUNNING:
    'Another index was running: one index runs at a time. This run left no index behind, so the next sync or nightly indexes the commit, or use Index again once that one ends.',
  // JOB-2: an AI job's call lost to sleep or the network ends INTERRUPTED, resumable and charged once
  PAUSED_BY_SLEEP:
    'Paused: the Mac slept, so the agent’s call stopped. Resume it to carry on: what it did is kept and nothing is charged twice.',
  NETWORK_LOST:
    'Paused: the network was lost, so the agent’s call stopped. Resume it to carry on: what it did is kept and nothing is charged twice.',
}

/** Why a job paused, in a few words (JOB-2): the Mac slept or the network was lost. */
const PAUSED: Record<string, string> = {
  PAUSED_BY_SLEEP: 'paused: the Mac slept',
  NETWORK_LOST: 'paused: the network was lost',
}

/** "paused: the Mac slept" or "paused: the network was lost" for a job those stopped, else undefined. */
export function pausedReason(error: string | undefined): string | undefined {
  const code = reasonCode(error)
  return code ? PAUSED[code] : undefined
}

/**
 * What happens next to a paused job (DESIGN §5): one the user started resumes by itself once the Mac has been awake a
 * minute with the network up, at most three times, if the app has not restarted since. Others wait for Resume.
 */
export function pausedNote(priority: string | undefined): string {
  return priority === 'user'
    ? 'You started it, so it resumes by itself once the Mac has been awake a minute with the network up, unless Skeptic restarted since. Or resume it now.'
    : 'Skeptic started this job itself, so it waits for you to resume it.'
}

/** The code a job error starts with, `CODE: reason`, or undefined. */
export function reasonCode(error: string | undefined): string | undefined {
  const match = /^([A-Z][A-Z0-9_]+):/.exec(error ?? '')
  return match ? match[1] : undefined
}

/** What the error's code means, when the screen knows it. */
export function reasonLabel(error: string | undefined): string | undefined {
  const code = reasonCode(error)
  return code ? REASON_LABELS[code] : undefined
}

const EVENT_LABELS: Record<string, string> = {
  queued: 'Queued',
  'stage-started': 'Stage',
  'claude-started': 'Agent started',
  'canary-hit': 'Canary hit',
  succeeded: 'Succeeded',
  failed: 'Failed',
  cancelled: 'Cancelled',
  'needs-attention': 'Needs attention',
  dismissed: 'Dismissed',
  settled: 'Status settled at start',
  'review-superseded': 'Replaced a stopped review',
  'review-outcome': 'Review outcome',
  'review-merged': 'Review merged',
  'export-outcome': 'Export outcome',
  'export-skipped': 'Export skipped',
  resumed: 'Resumed',
}

/** A readable name for an event type. An unknown type is shown as it is. */
export function eventLabel(type: string): string {
  return EVENT_LABELS[type] ?? type
}
