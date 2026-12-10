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

const COMMENT = /<!--[\s\S]*?-->/g
const UNCLOSED_COMMENT = /<!--[\s\S]*$/
// Tags, declarations, processing instructions and CDATA: anything from `<` with a name or `!`/`?` to its `>`
const MARKUP = /<(?:\/?[A-Za-z][^>]*|![^>]*|\?[^>]*)>/g

/** The text of a piece of raw HTML: comments and tags removed, the words between them kept. */
export function htmlText(raw: string): { text: string; hidden: boolean } {
  let text = raw.replace(COMMENT, '')
  const hidden = UNCLOSED_COMMENT.test(text)
  if (hidden) text = text.replace(UNCLOSED_COMMENT, '')
  text = text.replace(MARKUP, '')
  return { text, hidden }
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
