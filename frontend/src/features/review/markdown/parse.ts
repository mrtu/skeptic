import type { Root } from 'mdast'
import remarkGfm from 'remark-gfm'
import remarkParse from 'remark-parse'
import { unified, type PluggableList } from 'unified'
import { revealInvisible } from './text'

/**
 * The Markdown dialect of every preview: CommonMark with GitHub's extensions (tables, strikethrough, task lists,
 * autolink literals, footnotes), as react-markdown runs it in `SafeMarkdown`. The pre-post check reads the same tree,
 * so what it calls code, a link or HTML is what the preview and GitHub call so (wave UXb review, U10-1).
 */
export const REMARK_PLUGINS: PluggableList = [remarkGfm]

const processor = unified().use(remarkParse).use(REMARK_PLUGINS)

/** The mdast of a text, with positions and offsets, as the preview builds it before any display transform. */
export function parseMarkdown(text: string): Root {
  return processor.runSync(processor.parse(text)) as Root
}

interface ShownNode {
  type: string
  value?: string
  alt?: string | null
  children?: ShownNode[]
}

function reveal(node: ShownNode): void {
  if (typeof node.value === 'string') node.value = revealInvisible(node.value)
  if (typeof node.alt === 'string') node.alt = revealInvisible(node.alt)
  node.children?.forEach(reveal)
}

/**
 * The remark plugin that shows every invisible character as a visible marker (U10-2). It runs on the parsed tree, on
 * text, code, raw HTML and alt text, so character references are decoded first and `&#x202E;` shows as `⟨U+202E⟩`
 * like the character itself. Link targets keep theirs: the shown target is the parsed, percent-encoded URL.
 */
export function remarkRevealInvisible() {
  return (tree: ShownNode) => reveal(tree)
}
