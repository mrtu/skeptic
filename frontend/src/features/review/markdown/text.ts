/**
 * Bidirectional control characters: embeddings, overrides, isolates and the invisible marks. In a path, a title or a
 * line of code they reorder what is shown, so text that reads one way does another ("Trojan Source"). Untrusted
 * text never carries them to the screen: each is shown as a visible `⟨U+202E⟩` marker instead.
 */
const BIDI_CONTROLS = /[؜‎‏‪-‮⁦-⁩]/g

/** The text with every bidi control character replaced by a visible marker naming it. */
export function revealBidi(text: string): string {
  return text.replace(
    BIDI_CONTROLS,
    (c) => `⟨U+${c.codePointAt(0)!.toString(16).toUpperCase().padStart(4, '0')}⟩`,
  )
}
