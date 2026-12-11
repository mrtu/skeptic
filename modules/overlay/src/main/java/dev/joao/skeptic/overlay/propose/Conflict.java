package dev.joao.skeptic.overlay.propose;

/**
 * An existing question, flow or flag that a proposal would duplicate. The user sees both and may choose to replace
 * it (DESIGN §10). Untrusted text: render it as text, never as HTML.
 *
 * @param what what is duplicated, e.g. {@code flow question "how is an experiment saved?"}
 * @param existing the existing one as the overlay holds it, as JSON, to show beside the proposal
 * @param replaced whether the user chose to replace it. A validation is {@code ok} only when every conflict is
 */
public record Conflict(String what, String existing, boolean replaced) {}
