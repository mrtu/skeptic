package dev.joao.skeptic.overlay.read;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.overlay.OverlayNote;
import dev.joao.skeptic.core.overlay.OverlayQuery;
import dev.joao.skeptic.core.testing.InMemoryOverlay;
import dev.joao.skeptic.core.testing.OverlayQueryContract;
import java.util.Optional;

/** The fake, set up with the {@code fixtures/overlay} scenario by hand, passes the same contract as the reader. */
class InMemoryOverlayContractTest extends OverlayQueryContract {
    private static final CommitSha OVERLAY = CommitSha.of("a".repeat(40));
    private static final CommitSha CHANGED = CommitSha.of("b".repeat(40));
    private static final CommitSha UNINDEXED = CommitSha.of("c".repeat(40));

    @Override
    protected OverlayQuery overlay() {
        InMemoryOverlay o = new InMemoryOverlay(Optional.of(OVERLAY))
                .module("polymon", "polymon/")
                .module("polymon-graphql", "polymon/handlers/graphql/")
                .module("opal", "opal/")
                .changed(CHANGED, HANDLER_FILE)
                .unindexed(UNINDEXED);
        symbol(o, "polymon-graphql", HANDLER, HANDLER_FILE, "contract", HANDLER_CONTRACT);
        symbol(o, "polymon-graphql", HANDLER, HANDLER_FILE, "logic", HANDLER_LOGIC);
        symbol(o, "polymon-graphql", HANDLER, HANDLER_FILE, "flag", HANDLER_FLAG);
        symbol(o, "polymon-graphql", HANDLER, HANDLER_FILE, "finding", HANDLER_FINDING);
        symbol(o, "polymon", ADD_INTS, CALCULATOR_FILE, "contract", ADD_CONTRACT);
        symbol(o, "polymon", ADD_DOUBLES, CALCULATOR_FILE, "contract", ADD_CONTRACT);
        symbol(o, "polymon", GET_BY_ID, CONTROLLER_FILE, "contract", GET_BY_ID_CONTRACT);
        symbol(o, "polymon", GET_BY_ID, CONTROLLER_FILE, "flag", GET_BY_ID_FLAG);
        o.note(new OverlayNote(
                "polymon",
                "finding",
                Optional.empty(),
                Optional.of(RepoPath.of(CONTROLLER_FILE)),
                OPEN_FINDING,
                false));
        o.note(new OverlayNote(
                "polymon", "route", Optional.empty(), Optional.of(RepoPath.of(CONTROLLER_FILE)), ROUTE, false));
        return o;
    }

    private static void symbol(InMemoryOverlay o, String module, SymbolId id, String file, String kind, String text) {
        o.note(new OverlayNote(module, kind, Optional.of(id), Optional.of(RepoPath.of(file)), text, false));
    }

    @Override
    protected OverlayQuery noOverlay() {
        return new InMemoryOverlay(Optional.empty());
    }

    @Override
    protected CommitSha overlayCommit() {
        return OVERLAY;
    }

    @Override
    protected CommitSha changedCommit() {
        return CHANGED;
    }

    @Override
    protected CommitSha unindexedCommit() {
        return UNINDEXED;
    }
}
