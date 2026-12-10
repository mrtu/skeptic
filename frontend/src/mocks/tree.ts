import { http, HttpResponse, type HttpHandler } from 'msw'
import type { components } from '../api/schema'
import { CODE_MOCK_FULL_SHA, CODE_MOCK_PATHS, CODE_MOCK_SHA, CODE_MOCK_UNINDEXED_SHA } from './code'
import { DIFF_MOCK_FILE_COUNT, DIFF_MOCK_HEAD, diffMockFile } from './diff'

type TreeListing = components['schemas']['TreeListing']
type TreeEntry = TreeListing['entries'][number]

/**
 * Mocks for the lazy repository tree, `GET /api/code/{sha}/tree` (`TreeListing` in contracts/openapi.yaml), as the
 * app answers it: one folder at a time, folders first then by name, a 404 for a folder that is not at the commit.
 * Each mock commit has a repository: the forty-file PR's head holds its files (not the deleted one) among unchanged
 * ones, the code mocks' commits their five files, and any other commit a small repository shaped like the shared
 * PR mocks' (18287). Files no other mock serves are answered here with a few lines of Java, so an unchanged file opens.
 */

/** Unchanged files of the forty-file PR's head, beside its changed ones. One name holds a bidi override. */
export const TREE_MOCK_UNCHANGED = [
  'README.md',
  'build.gradle',
  'settings.gradle',
  'polymon/build.gradle',
  'polymon/src/main/java/io/netspring/polymon/PolymonApp.java',
  'polymon/src/main/java/io/netspring/polymon/graphql/SchemaWiring.java',
  'polymon/src/main/java/io/netspring/polymon/graphql/ExperimentQuery.java',
  'polymon/src/main/java/io/netspring/polymon/experiments/ExperimentRepository.java',
  'firewatch/build.gradle',
  'opal/src/main/java/io/netspring/opal/OpalClient.java',
  'opal/src/main/java/io/netspring/opal/OpalConfig.java',
  'docs/architecture.md',
  'docs/notes‮txt.java',
]

/** The unchanged file the e2e test opens read-only from the forty-file PR's tree. */
export const TREE_MOCK_UNCHANGED_FILE = 'polymon/src/main/java/io/netspring/polymon/PolymonApp.java'

/** The repository every other commit holds: the shared PR mocks' files and their neighbours. */
export const TREE_MOCK_DEFAULT = [
  'README.md',
  'build.gradle',
  'polymon/build.gradle',
  'polymon/handlers/ExperimentHandler.java',
  'polymon/handlers/ValidationService.java',
  'polymon/handlers/DashboardHandler.java',
  'polymon/db/QueryBuilder.java',
  'polymon/db/Migrations.java',
  'polymon/graphql/SchemaWiring.java',
  'firewatch/src/main/java/io/netspring/firewatch/Firewatch.java',
  'opal/src/main/java/io/netspring/opal/OpalClient.java',
]

const SHA = /^[0-9a-f]{40}$/

/** A repository's folders: path (`''` the root) to its entries, sorted as the app sorts them. */
function folders(paths: readonly string[]): Map<string, TreeEntry[]> {
  const byDir = new Map<string, Map<string, TreeEntry>>()
  const add = (dir: string, entry: TreeEntry) => {
    let entries = byDir.get(dir)
    if (!entries) {
      entries = new Map()
      byDir.set(dir, entries)
    }
    entries.set(entry.path, entry)
  }
  for (const path of paths) {
    const parts = path.split('/')
    parts.forEach((name, i) => {
      const dir = parts.slice(0, i).join('/')
      const full = parts.slice(0, i + 1).join('/')
      add(dir, { name, path: full, kind: i === parts.length - 1 ? 'FILE' : 'DIR' })
    })
  }
  const sorted = new Map<string, TreeEntry[]>()
  for (const [dir, entries] of byDir) {
    sorted.set(
      dir,
      [...entries.values()].sort((a, b) => {
        if (a.kind !== b.kind) return a.kind === 'DIR' ? -1 : 1
        return a.name < b.name ? -1 : a.name > b.name ? 1 : 0
      }),
    )
  }
  return sorted
}

const diffHeadPaths = [
  ...Array.from({ length: DIFF_MOCK_FILE_COUNT }, (_, i) => diffMockFile(i).changed).flatMap(
    (file) => (file.change === 'DELETED' ? [] : [file.path]),
  ),
  ...TREE_MOCK_UNCHANGED,
]

const repositories = new Map<string, Map<string, TreeEntry[]>>([
  [DIFF_MOCK_HEAD, folders(diffHeadPaths)],
  [CODE_MOCK_SHA, folders(CODE_MOCK_PATHS)],
  [CODE_MOCK_UNINDEXED_SHA, folders(CODE_MOCK_PATHS)],
  [CODE_MOCK_FULL_SHA, folders(CODE_MOCK_PATHS)],
])
const fallback = folders(TREE_MOCK_DEFAULT)

function repositoryAt(sha: string): Map<string, TreeEntry[]> | undefined {
  if (!SHA.test(sha)) return undefined
  return repositories.get(sha) ?? fallback
}

/** A few lines of Java, or of text, for a file no other mock serves. */
function contentOf(path: string): string {
  if (!path.endsWith('.java')) return `# ${path}\n\nA file of the mock repository.\n`
  const name = path.slice(path.lastIndexOf('/') + 1, -'.java'.length).replace(/[^A-Za-z0-9]/g, '')
  return [
    'package io.netspring.mock;',
    '',
    `/** ${name}, unchanged by the PR. */`,
    `public class ${name} {`,
    '  public int answer() {',
    '    return 42;',
    '  }',
    '}',
    '',
  ].join('\n')
}

const notFound = () => HttpResponse.json({ title: 'Not found', status: 404 }, { status: 404 })
const badRequest = () => HttpResponse.json({ title: 'Bad request', status: 400 }, { status: 400 })

export const treeHandlers: HttpHandler[] = [
  http.get('/api/code/:sha/tree', ({ params, request }) => {
    const repository = repositoryAt(params.sha as string)
    if (!repository) return notFound()
    const path = new URL(request.url).searchParams.get('path') ?? ''
    if (path.startsWith('/') || path.split('/').includes('..') || path.includes('\0')) {
      return badRequest()
    }
    const entries = repository.get(path)
    if (!entries) return notFound()
    const listing: TreeListing = {
      commit: params.sha as string,
      path,
      entries,
      truncated: false,
    }
    return HttpResponse.json(listing)
  }),

  // After the diff and code mocks: only the files they do not serve reach this
  http.get('/api/code/:sha/file', ({ params, request }) => {
    const sha = params.sha as string
    const repository = repositoryAt(sha)
    const path = new URL(request.url).searchParams.get('path') ?? ''
    if (!repository) return undefined
    const dir = path.includes('/') ? path.slice(0, path.lastIndexOf('/')) : ''
    if (!repository.get(dir)?.some((e) => e.path === path && e.kind === 'FILE')) return notFound()
    return HttpResponse.json({
      commit: sha,
      path,
      binary: false,
      content: contentOf(path),
      // The forty-file PR's head is indexed, as `mocks/diff.ts` says it. The rest are not
      ...(sha === DIFF_MOCK_HEAD
        ? {
            index: {
              commit: sha,
              state: 'READY',
              files: DIFF_MOCK_FILE_COUNT,
              resolutionRate: 1,
              unresolvedTypes: {},
              skippedUnits: 0,
            },
            indexed: true,
          }
        : { index: { commit: sha, state: 'NOT_INDEXED' }, indexed: false }),
    })
  }),
]
