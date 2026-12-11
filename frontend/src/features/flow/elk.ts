import ElkApi from 'elkjs/lib/elk-api.js'
// The worker script as a same-origin file: `worker-src 'self'` allows it, and ELK runs off the main thread with
// no `eval` (the GWT output has none)
import workerUrl from 'elkjs/lib/elk-worker.min.js?url'
import type { ElkLike } from './layout'

let shared: ElkLike | undefined

/** One ELK for the app, in a web worker started on first use. Imported only by the canvas's lazy chunk. */
export function workerElk(): ElkLike {
  shared ??= new ElkApi({ workerUrl })
  return shared
}
