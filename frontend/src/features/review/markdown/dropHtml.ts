/**
 * `html="drop"` for SafeMarkdown (wave UXa review, F23-1): raw HTML becomes its text, never markup. CommonMark runs
 * an HTML block to the next blank line, so removing raw nodes whole (`skipHtml`) also removed the text between the
 * tags: `<details><summary>Why</summary>The cache key ignores the org.</details>` showed nothing. Here tags and
 * complete comments go, the text stays as text nodes, and a comment with no end, which hides the rest of its block,
 * leaves a visible mark.
 */

/** Shown where an unclosed `<!--` hid the rest of an HTML block. */
export const HIDDEN_COMMENT_MARK = '[HTML comment not shown]'

interface MdNode {
  type: string
  value?: string
  children?: MdNode[]
}

/** A `<` that starts markup: a tag (`<a`, `</a`), a declaration or CDATA (`<!`), an instruction (`<?`). */
function startsMarkup(text: string, at: number): boolean {
  const next = text[at + 1] ?? ''
  if (next === '!' || next === '?') return true
  const letter = next === '/' ? (text[at + 2] ?? '') : next
  return /[A-Za-z]/.test(letter)
}

/**
 * The text of a piece of raw HTML: comments and tags removed, the words between them kept. A scan with `indexOf`,
 * linear in the text, where the regexes it replaces backtracked over every `<` with no `>` after it (wave UXb
 * review, U9-6: 65 KB of `<a<a` took 0.7 s per render).
 */
export function htmlText(raw: string): { text: string; hidden: boolean } {
  // Complete comments go. The first one with no end hides the rest
  let text = ''
  let hidden = false
  for (let at = 0; at < raw.length;) {
    const open = raw.indexOf('<!--', at)
    if (open < 0) {
      text += raw.slice(at)
      break
    }
    text += raw.slice(at, open)
    const close = raw.indexOf('-->', open + 4)
    if (close < 0) {
      hidden = true
      break
    }
    at = close + 3
  }
  // Then markup: from a `<` that starts it to the next `>`. With no `>` left, nothing after is markup
  let out = ''
  for (let at = 0; at < text.length;) {
    let open = text.indexOf('<', at)
    while (open >= 0 && !startsMarkup(text, open)) open = text.indexOf('<', open + 1)
    if (open < 0) {
      out += text.slice(at)
      break
    }
    const close = text.indexOf('>', open + 1)
    if (close < 0) {
      out += text.slice(at)
      break
    }
    out += text.slice(at, open)
    at = close + 1
  }
  return { text: out, hidden }
}

function inlineText(raw: string): MdNode[] {
  const { text, hidden } = htmlText(raw)
  const nodes: MdNode[] = []
  if (text !== '') nodes.push({ type: 'text', value: text })
  if (hidden)
    nodes.push({ type: 'emphasis', children: [{ type: 'text', value: HIDDEN_COMMENT_MARK }] })
  return nodes
}

function blockText(raw: string): MdNode[] {
  const { text, hidden } = htmlText(raw)
  // Lines of a block are words of one paragraph, as GitHub shows the text of a `<details>`
  const words = text
    .split('\n')
    .map((line) => line.trim())
    .filter((line) => line !== '')
    .join(' ')
  const children: MdNode[] = []
  if (words !== '') children.push({ type: 'text', value: words })
  if (hidden) {
    if (children.length > 0) children.push({ type: 'text', value: ' ' })
    children.push({ type: 'emphasis', children: [{ type: 'text', value: HIDDEN_COMMENT_MARK }] })
  }
  return children.length > 0 ? [{ type: 'paragraph', children }] : []
}

/** Phrasing parents hold inline HTML, the others hold HTML blocks. */
const BLOCK_PARENTS = new Set(['root', 'blockquote', 'listItem', 'footnoteDefinition'])

function walk(node: MdNode): void {
  if (!node.children) return
  const block = BLOCK_PARENTS.has(node.type)
  node.children = node.children.flatMap((child) => {
    if (child.type === 'html') {
      const raw = child.value ?? ''
      return block ? blockText(raw) : inlineText(raw)
    }
    walk(child)
    return [child]
  })
}

/** The remark plugin: every `html` node becomes text. */
export function remarkDropHtml() {
  return (tree: MdNode) => walk(tree)
}
