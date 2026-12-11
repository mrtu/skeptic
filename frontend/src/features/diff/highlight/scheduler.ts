/** The longest a slice of tokenizing holds the main thread, so scrolling stays smooth. */
export const SLICE_MS = 5

/** How long an idle callback may wait before it runs anyway, so colours come even while the page stays busy. */
const IDLE_TIMEOUT_MS = 300

interface Task {
  step: (until: number, now: () => number) => boolean
  resolve: () => void
  reject: (error: unknown) => void
}

const queue: Task[] = []
let pending = false

const now = () => performance.now()

interface IdleWindow {
  requestIdleCallback?: (
    callback: (deadline: { didTimeout: boolean; timeRemaining: () => number }) => void,
    options?: { timeout: number },
  ) => number
}

function request() {
  if (pending) return
  pending = true
  const idle = (window as IdleWindow).requestIdleCallback
  if (idle) {
    idle(
      (deadline) =>
        run(deadline.didTimeout ? SLICE_MS : Math.min(SLICE_MS, deadline.timeRemaining())),
      { timeout: IDLE_TIMEOUT_MS },
    )
  } else {
    setTimeout(() => run(SLICE_MS), 0)
  }
}

/** One slice: the tasks in turn, oldest first, until the slice's time is up. */
function run(budget: number) {
  pending = false
  const start = now()
  const until = start + Math.max(1, budget)
  try {
    work(until)
  } finally {
    // Each slice shows on the performance timeline, where the end-to-end test reads how long they took
    performance.measure?.(SLICE_MEASURE, { start, end: now() })
  }
  if (queue.length > 0) request()
}

/** The name of each slice's performance measure. */
export const SLICE_MEASURE = 'skeptic:highlight-slice'

function work(until: number) {
  while (queue.length > 0) {
    const task = queue[0]
    let done: boolean
    try {
      done = task.step(until, now)
    } catch (error) {
      queue.shift()
      task.reject(error)
      continue
    }
    if (done) {
      queue.shift()
      task.resolve()
    }
    if (now() >= until) break
  }
}

/**
 * Runs `step` in idle slices of at most {@link SLICE_MS}, after the tasks already queued, until it returns true. A
 * step that throws rejects. A task is never dropped: its result is cached for when the file comes back into view.
 */
export function inSlices(step: (until: number, now: () => number) => boolean): Promise<void> {
  return new Promise((resolve, reject) => {
    queue.push({ step, resolve, reject })
    request()
  })
}
