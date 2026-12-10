import { loader } from '@monaco-editor/react'
import * as monaco from 'monaco-editor'
import editorWorker from 'monaco-editor/esm/vs/editor/editor.worker?worker'
import cssWorker from 'monaco-editor/esm/vs/language/css/css.worker?worker'
import htmlWorker from 'monaco-editor/esm/vs/language/html/html.worker?worker'
import jsonWorker from 'monaco-editor/esm/vs/language/json/json.worker?worker'
import tsWorker from 'monaco-editor/esm/vs/language/typescript/ts.worker?worker'
import { installMonacoThemes } from './theme'
import { workerKind, type WorkerKind } from './workers'

// Imported only by the code that shows an editor (lazy chunks), so Monaco stays out of the entry bundle
const WORKERS: Record<WorkerKind, new () => Worker> = {
  editor: editorWorker,
  json: jsonWorker,
  css: cssWorker,
  html: htmlWorker,
  typescript: tsWorker,
}

self.MonacoEnvironment = {
  getWorker(_, label) {
    return new WORKERS[workerKind(label)]()
  },
}

// The editors follow the app's theme: skeptic-light or skeptic-dark, switched with it (UX §1.3)
loader.config({ monaco: installMonacoThemes(monaco) })
