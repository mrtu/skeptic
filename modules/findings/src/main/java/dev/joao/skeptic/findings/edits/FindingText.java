package dev.joao.skeptic.findings.edits;

import java.util.Optional;

/**
 * A finding's text in the skill's own fields (wave M2a review, X-1): the heading title and the {@code Where},
 * {@code What}, {@code Failure} and {@code Rule} lines. Each value is one line of Markdown, written into the review file
 * as given.
 *
 * <p>{@link PendingEdits} refuses a value that is blank, longer than its limit, has a line break ({@code \R}) or another
 * control character, carries a field marker such as {@code **Status:**} that would read as a second field, or names a
 * finding id of another PR or one this PR does not have (R022 would need a log row for it).
 *
 * @param failure required outside Nitpicks (R012)
 */
public record FindingText(String title, String where, String what, Optional<String> failure, String rule) {}
