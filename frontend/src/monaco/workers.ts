/** The Monaco web workers the app bundles. Each language service asks for its own by label. */
export type WorkerKind = 'editor' | 'json' | 'css' | 'html' | 'typescript'

const KINDS: Record<string, WorkerKind> = {
  json: 'json',
  css: 'css',
  scss: 'css',
  less: 'css',
  html: 'html',
  handlebars: 'html',
  razor: 'html',
  typescript: 'typescript',
  javascript: 'typescript',
}

/**
 * The worker for a label passed to `MonacoEnvironment.getWorker`. A language service given the plain editor
 * worker fails in the console, so every language with a service has its own (U3-3).
 */
export function workerKind(label: string): WorkerKind {
  return KINDS[label] ?? 'editor'
}
