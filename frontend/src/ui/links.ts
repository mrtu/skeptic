import { useQuery } from '@tanstack/react-query'
import { apiClient } from '../api/client'

const FULL_SHA = /^[0-9a-f]{40}$/

/** The URL when it parses and is `https`, otherwise undefined (UX §6). */
export function safeHttpsUrl(href: string): string | undefined {
  try {
    const url = new URL(href)
    return url.protocol === 'https:' && url.username === '' && url.password === ''
      ? url.href
      : undefined
  } catch {
    return undefined
  }
}

function base(githubUrl: string): string | undefined {
  const safe = safeHttpsUrl(githubUrl)
  return safe?.replace(/\/+$/, '')
}

/** `{githubUrl}/commit/{sha}` for a full 40-hex SHA, else undefined. Built from configuration, never PR data. */
export function commitUrl(githubUrl: string | undefined, sha: string): string | undefined {
  if (!githubUrl || !FULL_SHA.test(sha)) return undefined
  const root = base(githubUrl)
  return root ? `${root}/commit/${sha}` : undefined
}

/** `{githubUrl}/pull/{n}`, or with `/files` for the review page. */
export function pullUrl(
  githubUrl: string | undefined,
  pr: number,
  files = false,
): string | undefined {
  if (!githubUrl || !Number.isSafeInteger(pr) || pr < 1) return undefined
  const root = base(githubUrl)
  return root ? `${root}/pull/${pr}${files ? '/files' : ''}` : undefined
}

/**
 * The PR number in what the user typed: `18315`, `#18315`, or a pull request URL of the configured repository
 * (`{githubUrl}/pull/18315`, any of its subpages). Undefined for anything else.
 */
export function parsePrReference(input: string, githubUrl?: string): number | undefined {
  const text = input.trim()
  const plain = /^#?(\d{1,9})$/.exec(text)
  if (plain) {
    const n = Number(plain[1])
    return n > 0 ? n : undefined
  }
  const url = safeHttpsUrl(text)
  if (!url) return undefined
  const root = githubUrl ? base(githubUrl) : undefined
  const pattern = root
    ? new RegExp(`^${root.replace(/[.*+?^${}()|[\]\\]/g, '\\$&')}/pull/(\\d{1,9})(?:[/?#]|$)`)
    : /^https:\/\/github\.com\/[^/]+\/[^/]+\/pull\/(\d{1,9})(?:[/?#]|$)/
  const match = pattern.exec(url)
  const n = match ? Number(match[1]) : 0
  return n > 0 ? n : undefined
}

async function fetchMeta() {
  const { data, error } = await apiClient.GET('/api/meta')
  if (error || !data) throw new Error('Failed to fetch features')
  return data
}

/** `/api/meta`, once it has answered: one query the whole app shares. */
export function useMeta() {
  return useQuery({ queryKey: ['meta'], queryFn: fetchMeta }).data
}

/** `Meta.githubUrl`, once `/api/meta` has answered and when the server serves it. */
export function useGithubUrl(): string | undefined {
  const { data } = useQuery({
    queryKey: ['meta'],
    queryFn: fetchMeta,
    select: (meta) => meta.githubUrl,
  })
  return data
}
