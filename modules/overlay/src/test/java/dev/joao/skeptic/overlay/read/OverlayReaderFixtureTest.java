package dev.joao.skeptic.overlay.read;

import static dev.joao.skeptic.core.testing.OverlayQueryContract.ADD_CONTRACT;
import static dev.joao.skeptic.core.testing.OverlayQueryContract.ADD_DOUBLES;
import static dev.joao.skeptic.core.testing.OverlayQueryContract.ADD_INTS;
import static dev.joao.skeptic.core.testing.OverlayQueryContract.CONTROLLER_FILE;
import static dev.joao.skeptic.core.testing.OverlayQueryContract.GET_BY_ID;
import static dev.joao.skeptic.core.testing.OverlayQueryContract.GET_BY_NAME;
import static dev.joao.skeptic.core.testing.OverlayQueryContract.HANDLER;
import static dev.joao.skeptic.core.testing.OverlayQueryContract.HANDLER_CONTRACT;
import static dev.joao.skeptic.core.testing.OverlayQueryContract.HANDLER_FILE;
import static dev.joao.skeptic.core.testing.OverlayQueryContract.HANDLER_LOGIC;
import static dev.joao.skeptic.core.testing.OverlayQueryContract.ROUTE;
import static dev.joao.skeptic.overlay.read.OverlayFixture.GRAPHQL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.overlay.OverlayNote;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What {@code OverlayQueryContract} asks of a reader, over the rebuilt {@code fixtures/overlay} (OVL-3): modules named
 * by directory, {@code F-} hex finding ids, flags citing their own evidence, entries without parameters, findings
 * joined to a symbol by their evidence lines through the index. The coordinator can take these into the contract.
 */
class OverlayReaderFixtureTest {
    static final String HANDLER_FLAG = "Never reads the id argument: it always returns null, ExperimentHandler.java:26";
    static final String HANDLER_FINDING = "F-e5d8a2 [confirmed] getExperiment ignores its id argument.";
    static final String GET_FLAG =
            "Returns null for an unknown id instead of answering 404, rest/ExperimentController.java:19";
    static final String GET_CONTRACT = "Returns one experiment over REST, by id or by name.";
    static final String OPEN_FINDING = "F-3a9c1e [reported] listExperiments loads every experiment with no limit.";

    @TempDir
    Path tempDir;

    private OverlayFixture fixture;

    @BeforeEach
    void setUp() {
        fixture = new OverlayFixture(tempDir);
    }

    @Test
    void aSymbolNoteSaysWhenItWasJoinedByNameOnly() {
        OverlayReader overlay = fixture.reader();
        assertThat(overlay.forSymbol(HANDLER, fixture.overlay()))
                .as("joined through the index")
                .hasSize(4)
                .noneMatch(OverlayNote::byName);
        assertThat(overlay.forSymbol(HANDLER, fixture.other()))
                .as("no index: a guess by type and member name, and no lines to place a finding on")
                .extracting(OverlayNote::kind, OverlayNote::text, OverlayNote::byName)
                .containsExactlyInAnyOrder(
                        tuple("contract", HANDLER_CONTRACT, true),
                        tuple("logic", HANDLER_LOGIC, true),
                        tuple("flag", HANDLER_FLAG, true));
        assertThat(overlay.forModule("polymon", fixture.other()))
                .as("module notes are never a guess")
                .isNotEmpty()
                .noneMatch(OverlayNote::byName);
    }

    @Test
    void overlayCommitIsTheRootModulesSourceHash() {
        assertThat(fixture.reader().overlayCommit()).contains(fixture.overlay());
    }

    @Test
    void moduleOfTakesTheLongestScopePathAndTheRootOwnsTheRest() {
        OverlayReader overlay = fixture.reader();
        assertThat(overlay.moduleOf(RepoPath.of(HANDLER_FILE))).contains(GRAPHQL);
        assertThat(overlay.moduleOf(RepoPath.of(CONTROLLER_FILE))).contains("polymon");
        assertThat(overlay.moduleOf(RepoPath.of("polymon/handlers/Other.java"))).contains("polymon");
        assertThat(overlay.moduleOf(RepoPath.of(OverlayFixture.MIGRATION_FILE))).contains("opal");
        assertThat(overlay.moduleOf(RepoPath.of("polymonx/A.java"))).contains(".");
        assertThat(overlay.moduleOf(RepoPath.of("docs/README.md"))).contains(".");
    }

    @Test
    void forSymbolGivesContractLogicFlagsAndOpenFindings() {
        List<OverlayNote> notes = fixture.reader().forSymbol(HANDLER, fixture.overlay());
        assertThat(notes)
                .extracting(OverlayNote::kind, OverlayNote::text)
                .containsExactlyInAnyOrder(
                        tuple("contract", HANDLER_CONTRACT),
                        tuple("logic", HANDLER_LOGIC),
                        tuple("flag", HANDLER_FLAG),
                        tuple("finding", HANDLER_FINDING));
        assertThat(notes).allSatisfy(n -> {
            assertThat(n.module()).isEqualTo(GRAPHQL);
            assertThat(n.symbol()).contains(HANDLER);
            assertThat(n.path()).contains(RepoPath.of(HANDLER_FILE));
            assertThat(n.stale()).isFalse();
        });
    }

    @Test
    void notesAreStaleWhenTheirFileChanged() {
        OverlayReader overlay = fixture.reader();
        assertThat(overlay.forSymbol(HANDLER, fixture.changed()))
                .hasSize(3)
                .allSatisfy(n -> assertThat(n.stale()).isTrue());
        assertThat(overlay.forModule(GRAPHQL, fixture.changed()))
                .filteredOn(n -> n.kind().equals("finding") || n.kind().equals("flag"))
                .hasSize(2)
                .allSatisfy(n -> assertThat(n.stale()).isTrue());
        assertThat(overlay.forSymbol(ADD_INTS, fixture.changed()))
                .isNotEmpty()
                .allSatisfy(n -> assertThat(n.stale()).isFalse());
    }

    @Test
    void anEntryAboutAnOverloadedNameGoesToEveryOverload() {
        OverlayReader overlay = fixture.reader();
        for (var overload : List.of(ADD_INTS, ADD_DOUBLES)) {
            assertThat(overlay.forSymbol(overload, fixture.overlay()))
                    .extracting(OverlayNote::kind, OverlayNote::text, OverlayNote::module)
                    .contains(tuple("contract", ADD_CONTRACT, "polymon"));
        }
        for (var overload : List.of(GET_BY_ID, GET_BY_NAME)) {
            assertThat(overlay.forSymbol(overload, fixture.overlay()))
                    .extracting(OverlayNote::kind, OverlayNote::text)
                    .contains(tuple("contract", GET_CONTRACT), tuple("flag", GET_FLAG));
        }
    }

    @Test
    void aSymbolTheOverlayDoesNotKnowHasNoNotes() {
        OverlayReader overlay = fixture.reader();
        assertThat(overlay.forSymbol(
                        dev.joao.skeptic.core.model.SymbolId.of("io.example.Nope#nothing()"), fixture.overlay()))
                .isEmpty();
        assertThat(overlay.forSymbol(
                        dev.joao.skeptic.core.model.SymbolId.of(HANDLER.value() + "$lambda1"), fixture.overlay()))
                .isEmpty();
    }

    @Test
    void forModuleGivesOpenFindingsFlagsAndSurfaces() {
        List<OverlayNote> notes = fixture.reader().forModule("polymon", fixture.overlay());
        assertThat(notes)
                .extracting(OverlayNote::kind, OverlayNote::text)
                .contains(tuple("finding", OPEN_FINDING), tuple("flag", GET_FLAG), tuple("route", ROUTE));
        assertThat(notes).noneMatch(n -> n.text().contains("F-7b20d4"));
        assertThat(notes).allSatisfy(n -> assertThat(n.module()).isEqualTo("polymon"));
        assertThat(notes)
                .as("contract and logic stay per symbol, and findings name no symbol")
                .allSatisfy(n -> assertThat(n.symbol()).isEmpty())
                .extracting(OverlayNote::kind)
                .doesNotContain("contract", "logic");
    }

    @Test
    void aModuleTheOverlayDoesNotKnowHasNoNotes() {
        assertThat(fixture.reader().forModule("polymon-graphql", fixture.overlay()))
                .isEmpty();
    }
}
