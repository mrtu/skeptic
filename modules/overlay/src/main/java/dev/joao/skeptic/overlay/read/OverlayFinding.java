package dev.joao.skeptic.overlay.read;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * A finding from a module's {@code findings.json} (overlay format §1.5). Untrusted text.
 *
 * @param id as written, {@code F-} and 6 to 12 hex digits in the real overlay
 * @param module the module directory whose {@code findings.json} holds it
 * @param status as written, e.g. {@code reported}, {@code confirmed}, {@code fixed}
 * @param sourceHash the commit the evidence holds at, as written, when the finding gives one
 * @param stale an evidence file changed between the finding's commit (or its module's, when it gives none) and the
 *     viewed commit, or is gone, or the finding cites none
 */
public record OverlayFinding(
        String id,
        String module,
        String status,
        String summary,
        Optional<String> kind,
        Optional<String> severity,
        Optional<String> sourceHash,
        List<OverlayEvidence> evidence,
        boolean stale) {
    /**
     * The overlay's finding kinds, in its order ({@code tools/findings.py} {@code KINDS}). {@code findings import}
     * rejects a whole file on any other, so the {@code overlay_finding} MCP tool takes these only.
     */
    public static final List<String> KINDS =
            List.of("bug", "security", "reliability", "perf", "drift", "dead-code", "debt", "other");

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
        return !CLOSED.contains(status.toLowerCase(Locale.ROOT));
    }
}
