package dev.joao.skeptic.overlay.read;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * A finding from a module's {@code findings.json}. Untrusted text.
 *
 * @param status as written, e.g. {@code reported}, {@code confirmed}, {@code fixed}
 * @param symbol the overlay symbol the finding is on, when it names one
 * @param stale an evidence file changed between the overlay commit and the viewed commit, or is gone
 */
public record OverlayFinding(
        String id,
        String module,
        String status,
        String summary,
        Optional<String> kind,
        Optional<String> severity,
        Optional<String> symbol,
        List<OverlayEvidence> evidence,
        boolean stale) {
    private static final Set<String> CLOSED =
            Set.of("fixed", "wontfix", "won't-fix", "false-positive", "false_positive", "closed");

    public OverlayFinding {
        evidence = List.copyOf(evidence);
    }

    /** Whether the finding still stands: every status but {@code fixed}, {@code wontfix} and {@code false-positive}. */
    public boolean open() {
        return isOpen(status);
    }

    /** Whether a status means the finding still stands. Unknown statuses count as open. */
    public static boolean isOpen(String status) {
        return !CLOSED.contains(status.toLowerCase(java.util.Locale.ROOT));
    }
}
