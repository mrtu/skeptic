/**
 * Bidirectional control characters: embeddings, overrides, isolates and the invisible marks. In a path, a title or a
 * line of code they reorder what is shown, so text that reads one way does another ("Trojan Source"). Untrusted
 * text never carries them to the screen: each is shown as a visible `⟨U+202E⟩` marker instead.
 */
const BIDI_CONTROLS = /[؜‎‏‪-‮⁦-⁩]/g

function marker(c: string): string {
  return `⟨U+${c.codePointAt(0)!.toString(16).toUpperCase().padStart(4, '0')}⟩`
}

/** The text with every bidi control character replaced by a visible marker naming it. */
export function revealBidi(text: string): string {
  return text.replace(BIDI_CONTROLS, marker)
}

/**
 * Every character that shows nothing but is posted (wave UXb review, U10-2): the format characters (`\p{Cf}`: bidi
 * controls, zero-width characters, the word joiner family, U+206A to U+206F, the BOM and the tag characters
 * U+E0000 to U+E007F of "ASCII smuggling"), variation selectors, the Mongolian free variation selectors, the
 * combining grapheme joiner, the Khmer inherent vowels, and the fillers (Hangul, halfwidth Hangul, Braille blank).
 *
 * An emoji keeps its own: U+FE0E and U+FE0F right after a pictograph or a keycap base, and a zero-width joiner
 * between two pictographs, as in ❤️ or 👩‍💻. Anywhere else they count.
 */
export const INVISIBLE_SOURCE =
  '(?!\\u200D)\\p{Cf}' +
  '|[\\u034F\\u115F\\u1160\\u17B4\\u17B5\\u180B-\\u180F\\u2800\\u3164\\uFE00-\\uFE0D\\uFFA0\\u{E0100}-\\u{E01EF}]' +
  '|(?<![\\p{Extended_Pictographic}#*0-9])[\\uFE0E\\uFE0F]' +
  '|(?<![\\p{Extended_Pictographic}\\u{1F3FB}-\\u{1F3FF}\\uFE0F])\\u200D|\\u200D(?!\\p{Extended_Pictographic})'

const INVISIBLE_CHAR = new RegExp(INVISIBLE_SOURCE, 'gu')

/** Bidi controls, which reorder what is shown. */
export const BIDI_CHAR = /[؜‎‏‪-‮⁦-⁩]/u
/** Tag characters, which carry hidden ASCII. */
export const TAG_CHAR = /[\u{E0000}-\u{E007F}]/u

/** Each invisible run in a text, as code unit offsets, in order. */
export function invisibleRuns(text: string): { from: number; to: number }[] {
  const runs: { from: number; to: number }[] = []
  for (const m of text.matchAll(INVISIBLE_CHAR)) {
    const from = m.index
    const to = from + m[0].length
    const last = runs[runs.length - 1]
    if (last && last.to === from) last.to = to
    else runs.push({ from, to })
  }
  return runs
}

/** The text with every invisible character (`INVISIBLE_SOURCE`) replaced by a visible marker naming it. */
export function revealInvisible(text: string): string {
  return text.replace(INVISIBLE_CHAR, marker)
}
