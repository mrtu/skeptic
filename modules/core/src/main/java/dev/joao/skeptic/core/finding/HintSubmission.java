package dev.joao.skeptic.core.finding;

import java.util.Optional;

/** Input of the {@code submit_hint} tool. Text is at most {@link #MAX_TEXT} characters. */
public record HintSubmission(HintKind kind, Optional<AnchorInput> anchor, Optional<String> unitId, String text) {
    public static final int MAX_TEXT = 1000;
}
