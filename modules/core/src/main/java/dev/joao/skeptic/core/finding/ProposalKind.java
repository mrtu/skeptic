package dev.joao.skeptic.core.finding;

/**
 * What an agent's proposal on a finding changes (THR §2.3, §3.1), one per {@code propose_*} MCP tool. A job makes at
 * most one proposal of each kind.
 *
 * <p>Not {@code core.overlay.ProposalKind}, which names overlay write-backs.
 */
public enum ProposalKind {
    /** New values for some of the title, {@code Where}, {@code What}, {@code Failure} and {@code Rule}. */
    TEXT("propose_text"),
    /** A new severity. */
    SEVERITY("propose_severity"),
    /** Supporting {@code RELATED} anchors and optional {@code What} or {@code Failure} text, stored as a text edit. */
    EVIDENCE("propose_evidence"),
    /** A new primary anchor and the {@code Where} that names it. */
    ANCHOR("propose_anchor"),
    /** Void the finding. */
    VOID("propose_void"),
    /** Reopen a closed finding. */
    REOPEN("propose_reopen");

    private final String tool;

    ProposalKind(String tool) {
        this.tool = tool;
    }

    /** The MCP tool that makes a proposal of this kind, as named in {@code contracts/mcp-tools.json}. */
    public String tool() {
        return tool;
    }
}
