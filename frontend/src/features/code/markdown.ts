/**
 * Monaco renders hovers as Markdown. API text (signatures, Javadoc, symbol names) is untrusted (DESIGN §11.4), so
 * it goes in as escaped text: no HTML, no links, no images, whatever it holds.
 */

/** Every ASCII punctuation character can be backslash-escaped in CommonMark, which leaves it a literal. */
const PUNCTUATION = /[!"#$%&'()*+,\-./:;<=>?@[\\\]^_`{|}~]/g

/** Text that Markdown shows exactly as written. Line breaks are kept as hard breaks. */
export function escapeMarkdown(text: string): string {
  return text
    .replace(/\r\n?/g, '\n')
    .split('\n')
    .map((line) =>
      line
        .replace(PUNCTUATION, (c) => `\\${c}`)
        .replace(/^(\s+)/, (s) => '&nbsp;'.repeat(s.length)),
    )
    .join('  \n')
}

/** A fenced code block whose fence is longer than any backtick run in the text, so the text cannot end it. */
export function codeBlock(text: string, language = ''): string {
  const longest = Math.max(0, ...[...text.matchAll(/`+/g)].map((m) => m[0].length))
  const fence = '`'.repeat(Math.max(3, longest + 1))
  // The info string is ours, never the API's
  return `${fence}${language}\n${text.replace(/\r\n?/g, '\n')}\n${fence}`
}
