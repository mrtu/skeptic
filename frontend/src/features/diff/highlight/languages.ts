import type { Parser } from '@lezer/common'

/**
 * The languages the stacked diff colours, picked by file extension (UX-14). Kotlin and GraphQL have no Lezer parser
 * among the packages the app may add (`@lezer/*`, `@codemirror/lang-*`), so their files stay plain, as does any
 * other extension.
 */
export type LanguageId =
  | 'java'
  | 'typescript'
  | 'tsx'
  | 'javascript'
  | 'jsx'
  | 'sql'
  | 'yaml'
  | 'json'
  | 'markdown'
  | 'css'
  | 'html'

const EXTENSIONS: Record<string, LanguageId> = {
  java: 'java',
  ts: 'typescript',
  mts: 'typescript',
  cts: 'typescript',
  tsx: 'tsx',
  js: 'javascript',
  mjs: 'javascript',
  cjs: 'javascript',
  jsx: 'jsx',
  sql: 'sql',
  yaml: 'yaml',
  yml: 'yaml',
  json: 'json',
  md: 'markdown',
  markdown: 'markdown',
  css: 'css',
  html: 'html',
  htm: 'html',
}

/** The language of a path by its extension, or nothing for a file that stays plain. */
export function languageOf(path: string): LanguageId | undefined {
  const name = path.slice(path.lastIndexOf('/') + 1)
  const dot = name.lastIndexOf('.')
  if (dot <= 0) return undefined
  return Object.hasOwn(EXTENSIONS, name.slice(dot + 1).toLowerCase())
    ? EXTENSIONS[name.slice(dot + 1).toLowerCase()]
    : undefined
}

/**
 * The parser of a language, each in its own lazy chunk, so a Java-only PR loads the Java grammar alone. The rejected
 * promise of a chunk that failed to load leaves the file plain.
 */
export function loadParser(language: LanguageId): Promise<Parser> {
  switch (language) {
    case 'java':
      return import('./lang/java').then((m) => m.parser)
    case 'typescript':
    case 'tsx':
    case 'javascript':
    case 'jsx':
      return import('./lang/javascript').then((m) => m.parserFor(language))
    case 'sql':
      return import('./lang/sql').then((m) => m.parser)
    case 'yaml':
      return import('./lang/yaml').then((m) => m.parser)
    case 'json':
      return import('./lang/json').then((m) => m.parser)
    case 'markdown':
      return import('./lang/markdown').then((m) => m.parser)
    case 'css':
      return import('./lang/css').then((m) => m.parser)
    case 'html':
      return import('./lang/html').then((m) => m.parser)
  }
}
