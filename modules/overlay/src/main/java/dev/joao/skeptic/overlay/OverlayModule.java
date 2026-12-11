package dev.joao.skeptic.overlay;

import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.overlay.internal.propose.ProposalValidator;
import dev.joao.skeptic.overlay.internal.propose.SqliteProposals;
import dev.joao.skeptic.overlay.propose.ProposalSources;
import dev.joao.skeptic.overlay.propose.Proposals;
import dev.joao.skeptic.store.ModuleSchema;
import java.time.Clock;
import javax.sql.DataSource;

/** The overlay module's schema ({@code overlay_proposal}, {@code overlay_finding_out}) and its proposal store. */
public final class OverlayModule {
    /** Migrates after jobs (10) and workflows (20), whose ids its rows name, and after findings (30). */
    public static final ModuleSchema SCHEMA = new ModuleSchema("overlay", 40);

    private OverlayModule() {}

    /**
     * Overlay proposals, validated with {@code sources} at the overlay checkout's head and stored in the database. Also
     * the {@code ProposalSink} the MCP overlay tools hand proposals to.
     */
    public static Proposals proposals(DataSource dataSource, ProposalSources sources, Clock clock, UlidGenerator ids) {
        return new SqliteProposals(dataSource, new ProposalValidator(sources), sources.limits(), clock, ids);
    }
}
