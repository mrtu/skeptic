package dev.joao.skeptic.core.plan;

/**
 * A verifier's verdict on a finding (DESIGN §6.6), carried on a re-review so the agent does not re-argue a rejected
 * finding. None exist until Phase 5.
 *
 * @param findingId the finding's file id, such as {@code 18315-W1}
 * @param verdict the verifier's verdict, such as {@code REJECTED}
 * @param rationale the verifier's reason. Untrusted: shown as text
 */
public record VerifierVerdict(String findingId, String verdict, String rationale) {}
