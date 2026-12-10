import type { CodeLocation } from './types'

/** The URI scheme of editor models that hold a file at a commit: `skeptic-code://<sha>/<path>`. */
export const CODE_SCHEME = 'skeptic-code'

const SHA = /^[0-9a-f]{40}$/

/** The parts of a Monaco `Uri` this module reads, so it needs no Monaco. */
export interface UriParts {
  scheme: string
  authority: string
  path: string
}

/** The URI parts for a file at a commit. `path` is repository-relative. */
export function codeUriParts(sha: string, path: string): UriParts {
  return { scheme: CODE_SCHEME, authority: sha, path: `/${path}` }
}

/** The commit and path a code model URI names, or undefined for any other URI. */
export function parseCodeUri(uri: UriParts): { sha: string; path: string } | undefined {
  if (uri.scheme !== CODE_SCHEME || !SHA.test(uri.authority)) return undefined
  const path = uri.path.replace(/^\/+/, '')
  if (path === '' || path.split('/').includes('..')) return undefined
  return { sha: uri.authority, path }
}

/** `L120`, `L120C5`, or empty for no line. */
export function lineHash(line?: number, column?: number): string {
  if (!line || line < 1) return ''
  return column && column > 1 ? `L${line}C${column}` : `L${line}`
}

/** The line and column in a `#L120` or `#L120C5` hash. Anything else is no position. */
export function parseLineHash(hash: string): { line?: number; column?: number } {
  const match = /^#?L(\d{1,7})(?:C(\d{1,5}))?$/.exec(hash)
  if (!match) return {}
  const line = Number(match[1])
  if (line < 1) return {}
  const column = match[2] === undefined ? undefined : Number(match[2])
  return column && column >= 1 ? { line, column } : { line }
}

/**
 * The app path of the code screen for a location, for display and for links. With `base`, the screen offers
 * "Compare with base" against that commit (UI4-5).
 */
export function codeHref({ sha, path, line, column }: CodeLocation, base?: string): string {
  const encoded = path.split('/').map(encodeURIComponent).join('/')
  const hash = lineHash(line, column)
  return `/code/${sha}/${encoded}${base ? `?base=${base}` : ''}${hash ? `#${hash}` : ''}`
}

/**
 * The commit and path of a code screen pathname, `/code/<sha>/<path>`, the inverse of {@link codeHref}.
 * Undefined for any other pathname.
 */
export function parseCodePath(pathname: string): { sha: string; path: string } | undefined {
  const match = /^\/code\/([^/]+)\/(.+)$/.exec(pathname)
  if (!match || !SHA.test(match[1])) return undefined
  try {
    const path = match[2].split('/').map(decodeURIComponent).join('/')
    return { sha: match[1], path }
  } catch {
    return undefined
  }
}

/**
 * Same file and line. The column is ignored, so a click on the same line is not a new place. A PR page is one place
 * wherever its cursor was.
 */
export function sameLocation(a: CodeLocation, b: CodeLocation): boolean {
  if (a.pr !== undefined || b.pr !== undefined) return a.pr === b.pr
  return a.sha === b.sha && a.path === b.path && (a.line ?? 1) === (b.line ?? 1)
}

/** The app path of a trail entry: its PR page, or the code screen with the base it compares with. */
export function trailHref(location: CodeLocation): string {
  return location.pr !== undefined ? `/prs/${location.pr}` : codeHref(location, location.base)
}

export function shortSha(sha: string): string {
  return sha.slice(0, 10)
}

/** The file name of a repository path. */
export function fileName(path: string): string {
  return path.slice(path.lastIndexOf('/') + 1)
}
