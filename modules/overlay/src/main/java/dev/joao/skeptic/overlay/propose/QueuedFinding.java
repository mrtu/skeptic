package dev.joao.skeptic.overlay.propose;

import java.time.Instant;
import java.util.Optional;

/**
 * An overlay finding an agent reported, queued for import at the end of its job (DESIGN §12
 * {@code overlay_finding_out}). The payload is untrusted.
 *
 * @param validation the last validation. Its {@code normalized} JSON is the import row: evidence as {@code /path:line}
 *     in overlay-commit numbering, and the symbols it is on
 * @param overlayId the overlay's {@code F-} id once imported, when known
 */
public record QueuedFinding(
        String id,
        ProposalContext context,
        String module,
        String payloadJson,
        Validation validation,
        FindingOutStatus status,
        Instant createdAt,
        Optional<String> overlayId) {}
