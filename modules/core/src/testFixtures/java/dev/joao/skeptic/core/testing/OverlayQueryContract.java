package dev.joao.skeptic.core.testing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.overlay.OverlayNote;
import dev.joao.skeptic.core.overlay.OverlayQuery;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Behaviour every {@link OverlayQuery} must have, over the scenario in {@code fixtures/overlay} (see its README): three
 * modules, {@code polymon-graphql} nested inside {@code polymon}, describing {@code fixtures/minispring}.
 *
 * <p>An implementation gives the overlay, the commit it was generated from, and a commit at which
 * {@link #HANDLER_FILE} changed and every other file did not.
 */
public abstract class OverlayQueryContract {
    public static final String HANDLER_FILE = "polymon/handlers/graphql/ExperimentHandler.java";
    public static final String CALCULATOR_FILE = "polymon/overloads/Calculator.java";
    public static final String CONTROLLER_FILE = "polymon/rest/ExperimentController.java";

    public static final SymbolId HANDLER = SymbolId.of("io.example.polymon.handlers.graphql.ExperimentHandler"
            + "#getExperiment(io.example.polymon.handlers.graphql.DataFetcherContext)");
    public static final String HANDLER_CONTRACT =
            "Returns one experiment for the id in the fetcher context, or null when none exists.";
    public static final String HANDLER_LOGIC =
            "Reads the id argument, loads the experiment and maps it to the GraphQL shape.";
    public static final String HANDLER_FLAG = "Never reads the id argument: it always returns null."
            + " (evidence: polymon/handlers/graphql/ExperimentHandler.java:26)";
    public static final String HANDLER_FINDING =
            "F-polymon-graphql-0001 [confirmed] getExperiment ignores its id argument.";

    public static final SymbolId ADD_INTS = SymbolId.of("io.example.polymon.overloads.Calculator#add(int,int)");
    public static final SymbolId ADD_DOUBLES =
            SymbolId.of("io.example.polymon.overloads.Calculator#add(double,double)");
    public static final String ADD_CONTRACT = "Adds the numbers it is given and returns the sum.";

    public static final SymbolId GET_BY_ID =
            SymbolId.of("io.example.polymon.rest.ExperimentController#getExperiment(long)");
    public static final SymbolId GET_BY_NAME =
            SymbolId.of("io.example.polymon.rest.ExperimentController#getExperiment(java.lang.String)");
    public static final String GET_BY_ID_CONTRACT = "Returns the experiment with the given id over REST.";
    public static final String GET_BY_ID_FLAG = "Returns null for an unknown id instead of answering 404."
            + " (evidence: polymon/rest/ExperimentController.java:19)";

    public static final String OPEN_FINDING =
            "F-polymon-0001 [reported] listExperiments loads every experiment with no limit.";
    public static final String FIXED_FINDING_ID = "F-polymon-0002";
    public static final String ROUTE = "GET /api/experiments/{id}";

    /** An overlay holding the {@code fixtures/overlay} scenario. */
    protected abstract OverlayQuery overlay();

    /** An overlay with nothing configured. */
    protected abstract OverlayQuery noOverlay();

    /** The commit the scenario's overlay was generated from, as the implementation resolves it. */
    protected abstract CommitSha overlayCommit();

    /** A commit at which {@link #HANDLER_FILE} differs from {@link #overlayCommit()} and no other file does. */
    protected abstract CommitSha changedCommit();

    /**
     * A commit the index does not hold, at which no file the notes name differs from {@link #overlayCommit()}. The
     * index holds {@link #overlayCommit()}.
     */
    protected abstract CommitSha unindexedCommit();

    @Test
    void aSymbolNoteSaysWhenItWasJoinedByNameOnly() {
        OverlayQuery overlay = overlay();
        assertThat(overlay.forSymbol(HANDLER, overlayCommit()))
                .as("joined through the index")
                .hasSize(4)
                .noneMatch(OverlayNote::byName);
        assertThat(overlay.forSymbol(HANDLER, unindexedCommit()))
                .as("no index: a guess by type and member name")
                .extracting(OverlayNote::kind, OverlayNote::text, OverlayNote::byName)
                .containsExactlyInAnyOrder(
                        tuple("contract", HANDLER_CONTRACT, true),
                        tuple("logic", HANDLER_LOGIC, true),
                        tuple("flag", HANDLER_FLAG, true),
                        tuple("finding", HANDLER_FINDING, true));
        assertThat(overlay.forModule("polymon", unindexedCommit()))
                .as("module notes are never a guess")
                .isNotEmpty()
                .noneMatch(OverlayNote::byName);
    }

    @Test
    void overlayCommitIsTheModulesSourceHash() {
        assertThat(overlay().overlayCommit()).contains(overlayCommit());
    }

    @Test
    void moduleOfTakesTheLongestScopePath() {
        OverlayQuery overlay = overlay();
        assertThat(overlay.moduleOf(RepoPath.of(HANDLER_FILE))).contains("polymon-graphql");
        assertThat(overlay.moduleOf(RepoPath.of(CONTROLLER_FILE))).contains("polymon");
        assertThat(overlay.moduleOf(RepoPath.of("polymon/handlers/Other.java"))).contains("polymon");
        assertThat(overlay.moduleOf(RepoPath.of("opal/migrations/V001__CreateExperimentsTable.java")))
                .contains("opal");
        assertThat(overlay.moduleOf(RepoPath.of("polymonx/A.java"))).isEmpty();
        assertThat(overlay.moduleOf(RepoPath.of("docs/README.md"))).isEmpty();
    }

    @Test
    void forSymbolGivesContractLogicFlagsAndOpenFindings() {
        List<OverlayNote> notes = overlay().forSymbol(HANDLER, overlayCommit());
        assertThat(notes)
                .extracting(OverlayNote::kind, OverlayNote::text)
                .containsExactlyInAnyOrder(
                        tuple("contract", HANDLER_CONTRACT),
                        tuple("logic", HANDLER_LOGIC),
                        tuple("flag", HANDLER_FLAG),
                        tuple("finding", HANDLER_FINDING));
        assertThat(notes).allSatisfy(n -> {
            assertThat(n.module()).isEqualTo("polymon-graphql");
            assertThat(n.symbol()).contains(HANDLER);
            assertThat(n.path()).contains(RepoPath.of(HANDLER_FILE));
            assertThat(n.stale()).isFalse();
        });
    }

    @Test
    void notesAreStaleWhenTheirFileChanged() {
        OverlayQuery overlay = overlay();
        assertThat(overlay.forSymbol(HANDLER, changedCommit()))
                .hasSize(4)
                .allSatisfy(n -> assertThat(n.stale()).isTrue());
        assertThat(overlay.forSymbol(ADD_INTS, changedCommit()))
                .isNotEmpty()
                .allSatisfy(n -> assertThat(n.stale()).isFalse());
    }

    @Test
    void everyOverloadGetsAnEntryWrittenWithoutParameters() {
        OverlayQuery overlay = overlay();
        for (SymbolId overload : List.of(ADD_INTS, ADD_DOUBLES)) {
            assertThat(overlay.forSymbol(overload, overlayCommit()))
                    .extracting(OverlayNote::kind, OverlayNote::text, OverlayNote::module)
                    .contains(tuple("contract", ADD_CONTRACT, "polymon"));
        }
    }

    @Test
    void anEntryWrittenWithParametersGoesToThatOverloadOnly() {
        OverlayQuery overlay = overlay();
        assertThat(overlay.forSymbol(GET_BY_ID, overlayCommit()))
                .extracting(OverlayNote::kind, OverlayNote::text)
                .contains(tuple("contract", GET_BY_ID_CONTRACT), tuple("flag", GET_BY_ID_FLAG));
        assertThat(overlay.forSymbol(GET_BY_NAME, overlayCommit())).isEmpty();
    }

    @Test
    void aSymbolTheOverlayDoesNotKnowHasNoNotes() {
        OverlayQuery overlay = overlay();
        assertThat(overlay.forSymbol(SymbolId.of("io.example.Nope#nothing()"), overlayCommit()))
                .isEmpty();
        assertThat(overlay.forSymbol(SymbolId.of(HANDLER.value() + "$lambda1"), overlayCommit()))
                .isEmpty();
    }

    @Test
    void forModuleGivesOpenFindingsFlagsAndSurfaces() {
        List<OverlayNote> notes = overlay().forModule("polymon", overlayCommit());
        assertThat(notes)
                .extracting(OverlayNote::kind, OverlayNote::text)
                .contains(tuple("finding", OPEN_FINDING), tuple("flag", GET_BY_ID_FLAG), tuple("route", ROUTE));
        assertThat(notes).noneMatch(n -> n.text().contains(FIXED_FINDING_ID));
        assertThat(notes).allSatisfy(n -> assertThat(n.module()).isEqualTo("polymon"));
        assertThat(notes)
                .as("contract and logic stay per symbol")
                .extracting(OverlayNote::kind)
                .doesNotContain("contract", "logic");
    }

    @Test
    void aModuleTheOverlayDoesNotKnowHasNoNotes() {
        assertThat(overlay().forModule("nope", overlayCommit())).isEmpty();
    }

    @Test
    void noOverlayAnswersNothing() {
        OverlayQuery none = noOverlay();
        assertThat(none.overlayCommit()).isEmpty();
        assertThat(none.moduleOf(RepoPath.of(HANDLER_FILE))).isEmpty();
        assertThat(none.forSymbol(HANDLER, overlayCommit())).isEmpty();
        assertThat(none.forModule("polymon", overlayCommit())).isEmpty();
    }

    @Test
    void noteTextIsCleanAndBounded() {
        OverlayQuery overlay = overlay();
        List<OverlayNote> all = new ArrayList<>();
        for (SymbolId s : List.of(HANDLER, ADD_INTS, GET_BY_ID)) {
            all.addAll(overlay.forSymbol(s, overlayCommit()));
        }
        for (String m : List.of("polymon", "polymon-graphql", "opal")) {
            all.addAll(overlay.forModule(m, overlayCommit()));
        }
        assertThat(all).isNotEmpty().allSatisfy(n -> {
            assertThat(n.text()).isNotBlank().hasSizeLessThanOrEqualTo(2_000);
            assertThat(n.text().chars()).noneMatch(c -> Character.isISOControl(c) && c != '\n' && c != '\t');
        });
    }
}
