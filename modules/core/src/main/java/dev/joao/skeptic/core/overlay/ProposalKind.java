package dev.joao.skeptic.core.overlay;

/** Overlay write-back kinds (DESIGN §10). Findings import automatically, the rest need approval. */
public enum ProposalKind {
    FINDING,
    LEARN,
    FLOW,
    FLAG;

    public boolean needsApproval() {
        return this != FINDING;
    }
}
