export interface DiffPart {
  op: 'same' | 'del' | 'ins'
  text: string
}

/** Words and the spaces between them, so a diff keeps the spacing as it was. */
function tokens(text: string): string[] {
  return text.match(/\s+|[^\s]+/g) ?? []
}

/** Past this many token pairs the diff is the whole before against the whole after. */
const MAX_CELLS = 250_000

/**
 * A word diff of one field, before against after (a longest common subsequence of words). Plain strings in, plain
 * strings out: the caller renders each part as a text node.
 */
export function textDiff(before: string, after: string): DiffPart[] {
  const a = tokens(before)
  const b = tokens(after)
  if (a.length * b.length > MAX_CELLS) {
    return [
      ...(before ? [{ op: 'del' as const, text: before }] : []),
      ...(after ? [{ op: 'ins' as const, text: after }] : []),
    ]
  }
  // lcs[i][j]: the common length of a[i:] and b[j:]
  const lcs = Array.from({ length: a.length + 1 }, () => new Uint32Array(b.length + 1))
  for (let i = a.length - 1; i >= 0; i--) {
    for (let j = b.length - 1; j >= 0; j--) {
      lcs[i][j] = a[i] === b[j] ? lcs[i + 1][j + 1] + 1 : Math.max(lcs[i + 1][j], lcs[i][j + 1])
    }
  }
  const parts: DiffPart[] = []
  const push = (op: DiffPart['op'], text: string) => {
    const last = parts[parts.length - 1]
    if (last && last.op === op) last.text += text
    else parts.push({ op, text })
  }
  let i = 0
  let j = 0
  while (i < a.length && j < b.length) {
    if (a[i] === b[j]) {
      push('same', a[i])
      i++
      j++
    } else if (lcs[i + 1][j] >= lcs[i][j + 1]) {
      push('del', a[i++])
    } else {
      push('ins', b[j++])
    }
  }
  while (i < a.length) push('del', a[i++])
  while (j < b.length) push('ins', b[j++])
  return parts
}
