package dev.joao.skeptic.overlay.read;

import static dev.joao.skeptic.core.testing.OverlayQueryContract.ADD_CONTRACT;
import static dev.joao.skeptic.core.testing.OverlayQueryContract.ADD_INTS;
import static dev.joao.skeptic.core.testing.OverlayQueryContract.CALCULATOR_FILE;
import static dev.joao.skeptic.core.testing.OverlayQueryContract.CONTROLLER_FILE;
import static dev.joao.skeptic.core.testing.OverlayQueryContract.GET_BY_ID;
import static dev.joao.skeptic.core.testing.OverlayQueryContract.HANDLER;
import static dev.joao.skeptic.core.testing.OverlayQueryContract.HANDLER_CONTRACT;
import static dev.joao.skeptic.core.testing.OverlayQueryContract.HANDLER_FILE;
import static dev.joao.skeptic.overlay.read.OverlayFixture.GRAPHQL;
import static dev.joao.skeptic.overlay.read.OverlayFixture.GRAPHQL_FINDINGS;
import static dev.joao.skeptic.overlay.read.OverlayFixture.GRAPHQL_META;
import static dev.joao.skeptic.overlay.read.OverlayFixture.LIST;
import static dev.joao.skeptic.overlay.read.OverlayFixture.MIGRATE;
import static dev.joao.skeptic.overlay.read.OverlayFixture.MIGRATION_FILE;
import static dev.joao.skeptic.overlay.read.OverlayFixture.OPAL_INDEX;
import static dev.joao.skeptic.overlay.read.OverlayFixture.OPAL_META;
import static dev.joao.skeptic.overlay.read.OverlayFixture.POLYMON_FINDINGS;
import static dev.joao.skeptic.overlay.read.OverlayFixture.POLYMON_INDEX;
import static dev.joao.skeptic.overlay.read.OverlayFixture.POLYMON_META;
import static dev.joao.skeptic.overlay.read.OverlayFixture.SOURCE_HASH;
import static dev.joao.skeptic.overlay.read.OverlayFixture.SYNC;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.overlay.OverlayNote;
import dev.joao.skeptic.overlay.internal.read.Text;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The reader over a copy of {@code fixtures/overlay}: the real format (overlay format §1.7), join, staleness, reload. */
class OverlayReaderTest {
    @TempDir
    Path tempDir;

    private OverlayFixture fixture;

    @BeforeEach
    void setUp() {
        fixture = new OverlayFixture(tempDir);
    }

    private static List<String> texts(List<OverlayNote> notes) {
        return notes.stream().map(OverlayNote::text).toList();
    }

    private ModuleOverlay module(String name) {
        return fixture.reader().module(name, fixture.overlay()).orElseThrow();
    }

    // --- §1.7: modules are directories holding .ai/meta.json, named by their path

    @Test
    void findsEveryDirectoryHoldingAiMetaAndNamesItByItsPath() {
        OverlayReader reader = fixture.reader();
        assertThat(reader.modules()).containsExactly(".", "opal", "polymon", GRAPHQL);
        OverlayStatus status = reader.status();
        assertThat(status.modules()).isEqualTo(4);
        assertThat(status.loadedAt()).contains(fixture.clock.instant());
        assertThat(status.commit()).contains(fixture.overlay());
        assertThat(status.sourceHashIssues()).isEmpty();
        assertThat(status.errors())
                .as("the fixture's entry without a name is the only problem")
                .containsExactly(
                        new OverlayStatus.LoadError(POLYMON_INDEX, "1 symbol entries without a name are ignored"));
    }

    @Test
    void aDirectoryWithoutMetaIsNoModuleAndTheRootGlobalIndexIsNotRead() {
        fixture.write("docs/.ai/index.json", "{\"symbols\": []}");
        fixture.write("global-index.yaml", "modules:\n  - name: docs\n    scopePath: docs/\n");
        OverlayReader reader = fixture.reader();
        assertThat(reader.modules()).doesNotContain("docs");
        assertThat(reader.moduleOf(RepoPath.of("docs/a.md"))).contains(".");
    }

    @Test
    void skippedDirectoriesAndAiDirectoriesAreNotWalked() {
        fixture.write("node_modules/pkg/.ai/meta.json", "{}");
        fixture.write("polymon/build/.ai/meta.json", "{}");
        fixture.write("polymon/.ai/inner/.ai/meta.json", "{}");
        assertThat(fixture.reader().modules()).containsExactly(".", "opal", "polymon", GRAPHQL);
    }

    @Test
    void aDirectoryLinkIsNotWalked() throws IOException {
        Path outside = tempDir.resolve("outside");
        Files.createDirectories(outside.resolve("mod/.ai"));
        Files.writeString(outside.resolve("mod/.ai/meta.json"), "{}");
        Files.createSymbolicLink(fixture.file("linked"), outside);
        assertThat(fixture.reader().modules()).doesNotContain("linked/mod", "linked");
    }

    @Test
    void aWalkStopsAtItsBoundAndSaysSo() {
        OverlayReader reader = fixture.reader(OverlayLimits.defaults().withMaxWalkDirectories(1));
        assertThat(reader.modules()).containsExactly(".");
        assertThat(reader.status().errors())
                .contains(new OverlayStatus.LoadError(
                        ".", "the walk stopped after 1 directories, modules may be missing"));
        assertThat(fixture.reader().status().errors())
                .extracting(OverlayStatus.LoadError::message)
                .noneMatch(m -> m.startsWith("the walk stopped"));
    }

    @Test
    void modulesPastTheLimitAreDroppedInPathOrder() {
        OverlayReader reader = fixture.reader(OverlayLimits.defaults().withMaxModules(2));
        assertThat(reader.modules()).containsExactly(".", "opal");
        assertThat(reader.status().errors())
                .contains(new OverlayStatus.LoadError(".", "2 modules past the limit of 2 are ignored, from polymon"));
    }

    @Test
    void aModuleWithoutAnIndexIsLoadedWithoutError() {
        assertThat(module(".").symbols()).isZero();
        assertThat(fixture.reader().status().errors())
                .extracting(OverlayStatus.LoadError::file)
                .doesNotContain(".ai/index.json", "opal/.ai/surfaces.json", "opal/.ai/deps.json");
    }

    // --- §1.7: scoped by meta.json scope.path

    @Test
    void theScopeComesFromMetaScopePathNotTheDirectory() {
        fixture.replace(OPAL_META, "\"path\": \"opal\"", "\"path\": \"polymon/overloads\"");
        OverlayReader reader = fixture.reader();
        assertThat(reader.moduleOf(RepoPath.of(CALCULATOR_FILE))).contains("opal");
        assertThat(reader.moduleOf(RepoPath.of(MIGRATION_FILE))).contains(".");
        assertThat(reader.module("opal", fixture.overlay()).orElseThrow().scopePaths())
                .containsExactly("polymon/overloads/");
        assertThat(reader.entries("opal"))
                .extracting(OverlayEntry::file)
                .as("entry files resolve against the declared scope")
                .containsExactly(
                        Optional.of(RepoPath.of("polymon/overloads/migrations/V001__CreateExperimentsTable.java")));
    }

    @Test
    void withoutScopePathTheDirectoryIsTheScope() {
        fixture.replace(OPAL_META, "\"path\": \"opal\",", "");
        assertThat(fixture.reader().moduleOf(RepoPath.of(MIGRATION_FILE))).contains("opal");
        assertThat(module("opal").scopePaths()).containsExactly("opal/");
    }

    @Test
    void aScopePathLeavingTheRepositoryFallsBackToTheDirectory() {
        fixture.replace(OPAL_META, "\"path\": \"opal\"", "\"path\": \"../outside\"");
        OverlayReader reader = fixture.reader();
        assertThat(reader.moduleOf(RepoPath.of(MIGRATION_FILE))).contains("opal");
        assertThat(reader.status().errors())
                .contains(new OverlayStatus.LoadError(
                        OPAL_META, "scope.path is not a path in the repository, the directory is used"));
    }

    @Test
    void theRootModuleOwnsEveryPathNoOtherModuleDoes() {
        assertThat(module(".").scopePaths()).containsExactly("");
        assertThat(fixture.reader().moduleOf(RepoPath.of("third_party_stubs/x/A.java")))
                .contains(".");
    }

    @Test
    void twoModulesWithOneScopePathAreReported() {
        fixture.replace(OPAL_META, "\"path\": \"opal\"", "\"path\": \"polymon\"");
        OverlayReader reader = fixture.reader();
        assertThat(reader.moduleOf(RepoPath.of(CONTROLLER_FILE)))
                .as("the first in path order")
                .contains("opal");
        assertThat(reader.status().errors())
                .contains(new OverlayStatus.LoadError(
                        POLYMON_META, "the same scope path as module opal, which owns its files"));
    }

    @Test
    void moduleOfPrefersTheNestedScopePath() {
        OverlayReader reader = fixture.reader();
        assertThat(reader.moduleOf(RepoPath.of("polymon/handlers/graphql/sub/Deep.java")))
                .contains(GRAPHQL);
        assertThat(reader.moduleOf(RepoPath.of("polymon/handlers/graphqlx/A.java")))
                .contains("polymon");
        assertThat(reader.moduleOf(RepoPath.of("polymon/handlers/graphql"))).contains("polymon");
    }

    // --- §1.7: status.sourceHash and status.lastReviewedAt

    @Test
    void provenanceIsReadFromStatus() {
        ModuleOverlay polymon = module("polymon");
        assertThat(polymon.sourceHash()).contains(SOURCE_HASH);
        assertThat(polymon.reviewedAt()).contains("2026-11-30T10:00:00Z");
        assertThat(polymon.reviewedBy()).contains("fixture-pass-1");
        assertThat(fixture.reader()
                        .symbol(HANDLER, fixture.overlay())
                        .getFirst()
                        .reviewedAt())
                .contains("2026-11-28T10:00:00Z");
    }

    @Test
    void aTopLevelSourceHashIsNotTheModulesCommit() {
        String meta = "{\"sourceHash\": \"" + SOURCE_HASH + "\", \"reviewedAt\": \"2026-11-29\","
                + " \"scope\": {\"path\": \"opal\"}}";
        fixture.write(OPAL_META, meta);
        OverlayReader reader = fixture.reader();
        assertThat(reader.module("opal", fixture.overlay()).orElseThrow().sourceHash())
                .isEmpty();
        assertThat(reader.module("opal", fixture.overlay()).orElseThrow().reviewedAt())
                .isEmpty();
        assertThat(reader.status().sourceHashIssues())
                .containsExactly("module opal: no status.sourceHash, so its notes are stale");
        assertThat(reader.forSymbol(MIGRATE, fixture.overlay()))
                .filteredOn(n -> n.module().equals("opal"))
                .hasSize(2)
                .allSatisfy(n -> assertThat(n.stale()).isTrue());
    }

    @Test
    void aSourceHashThatIsNotAHashIsReportedAndLeftOut() {
        fixture.replace(OPAL_META, SOURCE_HASH, "not-a-hash");
        OverlayReader reader = fixture.reader();
        assertThat(reader.overlayCommit()).contains(fixture.overlay());
        assertThat(reader.status().errors())
                .contains(new OverlayStatus.LoadError(OPAL_META, "status.sourceHash is not a commit hash"));
        assertThat(reader.module("opal", fixture.overlay()).orElseThrow().sourceHash())
                .isEmpty();
    }

    // --- §1.7: each module's own commit, no majority vote

    @Test
    void theOverlayCommitIsTheRootModulesEvenWhenMostModulesAreElsewhere() {
        for (String meta : List.of(POLYMON_META, GRAPHQL_META, OPAL_META)) {
            fixture.replace(meta, SOURCE_HASH, fixture.changed().hex());
        }
        OverlayReader reader = fixture.reader();
        assertThat(reader.overlayCommit()).contains(fixture.overlay());
        assertThat(reader.status().sourceHashIssues())
                .as("modules at other commits are normal")
                .isEmpty();
    }

    @Test
    void withoutARootModuleTheOverlayCommitIsTheNewestModuleCommit() throws IOException {
        Files.delete(fixture.file(".ai/meta.json"));
        fixture.replace(OPAL_META, SOURCE_HASH, fixture.changed().hex());
        assertThat(fixture.reader().overlayCommit()).contains(fixture.changed());
    }

    @Test
    void withoutARootModuleAndNoNewestCommitThereIsNoOverlayCommit() throws IOException {
        Files.delete(fixture.file(".ai/meta.json"));
        fixture.replace(OPAL_META, SOURCE_HASH, fixture.changed().hex());
        fixture.replace(POLYMON_META, SOURCE_HASH, fixture.other().hex());
        assertThat(fixture.reader().overlayCommit()).isEmpty();
    }

    @Test
    void aModuleIsJudgedAgainstItsOwnCommit() {
        fixture.replace(GRAPHQL_META, SOURCE_HASH, fixture.changed().hex());
        fixture.replace(GRAPHQL_FINDINGS, SOURCE_HASH, fixture.changed().hex());
        OverlayReader reader = fixture.reader();
        assertThat(reader.symbol(HANDLER, fixture.changed()).getFirst().stale())
                .as("written at changed, viewed at changed")
                .isFalse();
        assertThat(reader.symbol(HANDLER, fixture.overlay()).getFirst().stale())
                .as("the handler differs between changed and overlay")
                .isTrue();
        assertThat(reader.symbol(ADD_INTS, fixture.changed()).getFirst().stale())
                .as("polymon is still at overlay, where the calculator is the same")
                .isFalse();
    }

    @Test
    void aFindingIsJudgedAgainstItsOwnSourceHash() {
        fixture.replace(GRAPHQL_FINDINGS, SOURCE_HASH, fixture.changed().hex());
        OverlayReader reader = fixture.reader();
        assertThat(reader.module(GRAPHQL, fixture.changed()).orElseThrow().openFindings())
                .singleElement()
                .satisfies(f -> {
                    assertThat(f.sourceHash()).contains(fixture.changed().hex());
                    assertThat(f.stale())
                            .as("its evidence is the same at changed")
                            .isFalse();
                });
        assertThat(reader.module(GRAPHQL, fixture.changed()).orElseThrow().flags())
                .as("the flag has no commit of its own: its module's, where the handler differs")
                .singleElement()
                .extracting(OverlayFlag::stale)
                .isEqualTo(true);
    }

    @Test
    void aFindingWithAnUnknownSourceHashFallsBackToItsModulesCommit() {
        fixture.replace(GRAPHQL_FINDINGS, SOURCE_HASH, "abcdef1234567");
        OverlayReader reader = fixture.reader();
        assertThat(reader.module(GRAPHQL, fixture.overlay()).orElseThrow().openFindings())
                .singleElement()
                .extracting(OverlayFinding::stale)
                .isEqualTo(false);
        assertThat(reader.module(GRAPHQL, fixture.changed()).orElseThrow().openFindings())
                .singleElement()
                .extracting(OverlayFinding::stale)
                .isEqualTo(true);
    }

    @Test
    void withoutAnyResolvableCommitEverythingIsStale() {
        for (String meta : List.of(".ai/meta.json", POLYMON_META, GRAPHQL_META, OPAL_META)) {
            fixture.replace(meta, SOURCE_HASH, "1234567890abcdef");
        }
        OverlayReader reader = fixture.reader();
        assertThat(reader.overlayCommit()).isEmpty();
        assertThat(reader.status().sourceHashIssues())
                .hasSize(4)
                .first()
                .asString()
                .isEqualTo("module .: sourceHash 1234567890abcdef is not in Skeptic's clone");
        assertThat(reader.forSymbol(ADD_INTS, fixture.overlay()))
                .allSatisfy(n -> assertThat(n.stale()).isTrue());
    }

    @Test
    void anUnresolvedCommitIsRetriedAtTheNextCheck() {
        java.util.concurrent.atomic.AtomicBoolean fetched = new java.util.concurrent.atomic.AtomicBoolean();
        dev.joao.skeptic.core.git.GitObjects git =
                (dev.joao.skeptic.core.git.GitObjects) java.lang.reflect.Proxy.newProxyInstance(
                        getClass().getClassLoader(),
                        new Class<?>[] {dev.joao.skeptic.core.git.GitObjects.class},
                        (proxy, method, args) -> {
                            if (method.getName().equals("resolve") && !fetched.get()) {
                                return Optional.empty();
                            }
                            return method.invoke(fixture.objects, args);
                        });
        OverlayReader reader = new OverlayReader(fixture.checkout, git, fixture.facts, fixture.clock);
        assertThat(reader.overlayCommit()).isEmpty();
        assertThat(reader.status().sourceHashIssues()).hasSize(4);

        fetched.set(true);
        assertThat(reader.overlayCommit()).as("not before the interval").isEmpty();
        fixture.clock.advance(Duration.ofSeconds(3));
        assertThat(reader.overlayCommit()).contains(fixture.overlay());
        assertThat(reader.status().sourceHashIssues()).isEmpty();
    }

    // --- §1.7: entry name with the namespace prefix, file against the scope path

    @Test
    void anEntryNameWithANamespacePrefixJoins() {
        SymbolOverlay get =
                fixture.reader().symbol(GET_BY_ID, fixture.overlay()).getFirst();
        assertThat(get.overlaySymbol()).isEqualTo("svc.ExperimentController.getExperiment");
        assertThat(get.module()).isEqualTo("polymon");
        assertThat(get.join()).isEqualTo(JoinKind.INDEX);
        assertThat(fixture.reader().symbol(SYNC, fixture.overlay()))
                .singleElement()
                .satisfies(s -> {
                    assertThat(s.overlaySymbol()).isEqualTo("gql.CommonFetchers.sync");
                    assertThat(s.join()).isEqualTo(JoinKind.INDEX);
                    assertThat(s.ambiguous()).isFalse();
                });
    }

    @Test
    void anEntryFileIsResolvedAgainstItsModulesScope() {
        assertThat(fixture.reader().symbol(HANDLER, fixture.overlay()))
                .singleElement()
                .satisfies(s -> assertThat(s.file()).contains(RepoPath.of(HANDLER_FILE)));
        assertThat(fixture.reader().entries("polymon"))
                .extracting(OverlayEntry::name, OverlayEntry::file)
                .contains(tuple("Calculator.add", Optional.of(RepoPath.of(CALCULATOR_FILE))));
    }

    @Test
    void anEntryFileWithALeadingSlashIsRepositoryRelative() {
        fixture.replace(OPAL_INDEX, "\"migrations/V001", "\"/opal/migrations/V001");
        assertThat(fixture.reader().symbol(MIGRATE, fixture.overlay()))
                .singleElement()
                .satisfies(s -> {
                    assertThat(s.file()).contains(RepoPath.of(MIGRATION_FILE));
                    assertThat(s.join()).isEqualTo(JoinKind.INDEX);
                });
    }

    @Test
    void entriesAreListedWithKindAndWhetherTheyJoin() {
        assertThat(fixture.reader().entries("polymon"))
                .extracting(OverlayEntry::name, OverlayEntry::kind, OverlayEntry::joinable)
                .containsExactly(
                        tuple("Calculator.add", "method", true),
                        tuple("svc.ExperimentController.getExperiment", "method", true),
                        tuple("ExperimentController.listExperiments", "method", true),
                        tuple("ExperimentController", "class", true),
                        tuple("Main", "class", true),
                        tuple("graphqlSchema", "module", false));
        assertThat(fixture.reader().entries("polymon"))
                .allSatisfy(e -> assertThat(e.module()).isEqualTo("polymon"));
        assertThat(fixture.reader().entries("nope")).isEmpty();
    }

    // --- join

    @Test
    void anOverloadedNameJoinsEveryOverloadAndIsAmbiguous() {
        OverlayReader reader = fixture.reader();
        SymbolOverlay add = reader.symbol(ADD_INTS, fixture.overlay()).getFirst();
        assertThat(add.join()).isEqualTo(JoinKind.INDEX);
        assertThat(add.ambiguous()).isTrue();
        assertThat(add.overlaySymbol()).isEqualTo("Calculator.add");
        assertThat(add.symbol()).isEqualTo(ADD_INTS);
        assertThat(add.file()).contains(RepoPath.of(CALCULATOR_FILE));
        assertThat(add.contract()).contains(ADD_CONTRACT);
        assertThat(add.logic()).contains("Plain arithmetic with no overflow check.");
        assertThat(reader.symbol(GET_BY_ID, fixture.overlay()).getFirst().ambiguous())
                .isTrue();

        SymbolOverlay handler = reader.symbol(HANDLER, fixture.overlay()).getFirst();
        assertThat(handler.join()).isEqualTo(JoinKind.INDEX);
        assertThat(handler.ambiguous()).as("one getExperiment in the handler").isFalse();
        assertThat(reader.forSymbol(ADD_INTS, fixture.overlay()))
                .as("joined through the index, no note is a guess (OVL1-11)")
                .isNotEmpty()
                .noneMatch(OverlayNote::byName);
    }

    @Test
    void aTypeEntryJoinsToTheTypeAndIsNeverAmbiguous() {
        SymbolId type = SymbolId.of("io.example.polymon.handlers.graphql.ExperimentHandler");
        assertThat(fixture.reader().symbol(type, fixture.overlay()))
                .singleElement()
                .satisfies(s -> {
                    assertThat(s.contract()).contains("Wires the experiment query and mutation fields.");
                    assertThat(s.ambiguous()).isFalse();
                    assertThat(s.join()).isEqualTo(JoinKind.INDEX);
                });
    }

    @Test
    void anEntryInAnotherFileThanTheIndexSaysIsNotJoinedThroughTheIndex() {
        fixture.replace(POLYMON_INDEX, "\"overloads/Calculator.java\"", "\"overloads/Other.java\"");
        SymbolOverlay add = fixture.reader().symbol(ADD_INTS, fixture.overlay()).getFirst();
        assertThat(add.join()).as("its file holds no code: it may have moved").isEqualTo(JoinKind.NAME);
        assertThat(add.file()).contains(RepoPath.of("polymon/overloads/Other.java"));
        assertThat(fixture.reader().forSymbol(ADD_INTS, fixture.overlay()))
                .as("OVL1-11: a note joined by name says it is a guess")
                .isNotEmpty()
                .allMatch(OverlayNote::byName);
    }

    @Test
    void noGuessByNameWhileTheEntrysFileStillHoldsCode() {
        fixture.replace(POLYMON_INDEX, "\"overloads/Calculator.java\"", "\"rest/ExperimentController.java\"");
        assertThat(fixture.reader().symbol(ADD_INTS, fixture.overlay())).isEmpty();
    }

    @Test
    void withoutAnIndexTheJoinIsByNameAndSaysSo() {
        List<SymbolOverlay> add = fixture.reader().symbol(ADD_INTS, fixture.other());
        assertThat(add).singleElement().satisfies(s -> {
            assertThat(s.join()).isEqualTo(JoinKind.NAME);
            assertThat(s.ambiguous()).isFalse();
            assertThat(s.contract()).contains(ADD_CONTRACT);
            assertThat(s.stale()).isFalse();
            assertThat(s.findings()).isEmpty();
        });
        assertThat(fixture.reader().forSymbol(ADD_INTS, fixture.other()))
                .isNotEmpty()
                .allMatch(OverlayNote::byName);
    }

    @Test
    void aSymbolTheIndexDoesNotHoldIsJoinedByName() {
        SymbolId notIndexed = SymbolId.of("io.example.polymon.overloads.Calculator#add(long,long)");
        assertThat(fixture.reader().symbol(notIndexed, fixture.overlay()))
                .singleElement()
                .extracting(SymbolOverlay::join)
                .isEqualTo(JoinKind.NAME);
    }

    @Test
    void theEntrysTypesMustBeTheInnermostOfTheSymbols() {
        OverlayReader reader = fixture.reader();
        assertThat(reader.symbol(SymbolId.of("io.example.other.Calculator#add(int,int)"), fixture.other()))
                .as("the package is not in the name: any Calculator, by name")
                .hasSize(1);
        assertThat(reader.symbol(SymbolId.of("io.example.Outer$Calculator#add(int,int)"), fixture.other()))
                .as("a nested Calculator still ends in Calculator")
                .hasSize(1);
        assertThat(reader.symbol(SymbolId.of("io.example.polymon.overloads.Calculator#sub(int,int)"), fixture.other()))
                .isEmpty();
        assertThat(reader.symbol(
                        SymbolId.of("io.example.polymon.overloads.Calculator$Inner#add(int)"), fixture.other()))
                .isEmpty();
    }

    @Test
    void aNestedTypeEntryMatchesTheDollarForm() {
        fixture.write(OPAL_INDEX, """
                {"symbols": [{"name": "Outer.Inner.run", "kind": "method", "file": "Outer.java", "contract": "Runs."},
                             {"name": "Outer.Inner", "kind": "class", "file": "Outer.java", "contract": "Inner."},
                             {"name": "Outer.Outer", "kind": "constructor", "file": "Outer.java", "contract": "Makes."}]}
                """);
        OverlayReader reader = fixture.reader();
        assertThat(texts(reader.forSymbol(SymbolId.of("io.example.opal.Outer$Inner#run()"), fixture.other())))
                .containsExactly("Runs.");
        assertThat(texts(reader.forSymbol(SymbolId.of("io.example.opal.Outer$Inner"), fixture.other())))
                .containsExactly("Inner.");
        assertThat(texts(reader.forSymbol(SymbolId.of("io.example.opal.Outer#<init>(int)"), fixture.other())))
                .containsExactly("Makes.");
    }

    // --- §1.7: string evidence, and findings joined by their lines

    @Test
    void findingEvidenceStringsResolveAgainstTheScopeOrTheRepository() {
        ModuleOverlay polymon = module("polymon");
        assertThat(polymon.openFindings()).extracting(OverlayFinding::id).containsExactly("F-3a9c1e", "F-c41f09e2");
        assertThat(polymon.openFindings().getFirst().evidence())
                .containsExactly(new OverlayEvidence(RepoPath.of(CONTROLLER_FILE), 24, 27));
        assertThat(polymon.openFindings().get(1).evidence())
                .containsExactly(
                        new OverlayEvidence(RepoPath.of(MIGRATION_FILE), 9, 11),
                        new OverlayEvidence(RepoPath.of(OverlayFixture.MODEL_FILE), 5));
        assertThat(polymon.openFindings().getFirst()).satisfies(f -> {
            assertThat(f.kind()).contains("perf");
            assertThat(f.severity()).contains("medium");
            assertThat(f.status()).isEqualTo("reported");
            assertThat(f.module()).isEqualTo("polymon");
            assertThat(f.sourceHash()).contains(SOURCE_HASH);
        });
    }

    @Test
    void aFindingIsOnTheSymbolItsEvidenceLinesFallIn() {
        OverlayReader reader = fixture.reader();
        assertThat(reader.symbol(LIST, fixture.overlay()).getFirst().findings())
                .extracting(OverlayFinding::id)
                .containsExactly("F-3a9c1e");
        assertThat(reader.symbol(GET_BY_ID, fixture.overlay()).getFirst().findings())
                .as("lines 17 to 21, the finding cites 24 to 27")
                .isEmpty();
        assertThat(reader.symbol(MIGRATE, fixture.overlay()).getFirst().findings())
                .as("polymon's finding cites opal's file with a leading /")
                .extracting(OverlayFinding::id, OverlayFinding::module)
                .containsExactly(tuple("F-c41f09e2", "polymon"));
    }

    @Test
    void aFindingWhoseFileChangedSinceItsCommitIsNotPlacedOnASymbol() {
        fixture.facts.at(fixture.changed()).method(HANDLER.value(), HANDLER_FILE, 24, 27);
        OverlayReader reader = fixture.reader();
        assertThat(reader.symbol(HANDLER, fixture.changed())).singleElement().satisfies(s -> {
            assertThat(s.join()).isEqualTo(JoinKind.INDEX);
            assertThat(s.findings()).as("its lines may mean something else now").isEmpty();
        });
    }

    @Test
    void aFindingEndingBeforeTheSymbolOrStartingAfterItIsNotOnIt() {
        fixture.replace(GRAPHQL_FINDINGS, "ExperimentHandler.java:24-27", "ExperimentHandler.java:20-23");
        assertThat(fixture.reader()
                        .symbol(HANDLER, fixture.overlay())
                        .getFirst()
                        .findings())
                .isEmpty();
        fixture.replace(GRAPHQL_FINDINGS, "ExperimentHandler.java:20-23", "ExperimentHandler.java:28");
        assertThat(fixture.reader()
                        .symbol(HANDLER, fixture.overlay())
                        .getFirst()
                        .findings())
                .isEmpty();
        fixture.replace(GRAPHQL_FINDINGS, "ExperimentHandler.java:28", "ExperimentHandler.java:27");
        assertThat(fixture.reader()
                        .symbol(HANDLER, fixture.overlay())
                        .getFirst()
                        .findings())
                .hasSize(1);
    }

    @Test
    void aFindingCitedTwiceInOneFileIsShownOnce() {
        fixture.replace(
                GRAPHQL_FINDINGS,
                "\"ExperimentHandler.java:24-27\"",
                "\"ExperimentHandler.java:24\", \"ExperimentHandler.java:26\"");
        assertThat(fixture.reader().forSymbol(HANDLER, fixture.overlay()))
                .filteredOn(n -> n.kind().equals("finding"))
                .hasSize(1);
    }

    @Test
    void aClosedFindingIsNeverOnASymbol() {
        fixture.replace(POLYMON_FINDINGS, "\"status\": \"reported\"", "\"status\": \"wontfix\"");
        assertThat(fixture.reader().symbol(LIST, fixture.overlay()).getFirst().findings())
                .isEmpty();
    }

    @Test
    void forSymbolNotesOfAFindingCarryItsEvidenceFile() {
        assertThat(fixture.reader().forSymbol(MIGRATE, fixture.overlay()))
                .extracting(OverlayNote::kind, OverlayNote::path, OverlayNote::module)
                .containsExactly(
                        tuple("contract", Optional.of(RepoPath.of(MIGRATION_FILE)), "opal"),
                        tuple("logic", Optional.of(RepoPath.of(MIGRATION_FILE)), "opal"),
                        tuple("finding", Optional.of(RepoPath.of(MIGRATION_FILE)), "polymon"));
    }

    @Test
    void aFlagCitesItsEvidenceResolvedAgainstTheScope() {
        ModuleOverlay polymon = module("polymon");
        assertThat(polymon.flags()).singleElement().satisfies(f -> {
            assertThat(f.symbol()).isEqualTo("svc.ExperimentController.getExperiment");
            assertThat(f.evidence()).isEqualTo("polymon/rest/ExperimentController.java:19");
            assertThat(f.location()).contains(new OverlayEvidence(RepoPath.of(CONTROLLER_FILE), 19));
            assertThat(f.at()).contains("2026-11-30T09:00:00Z");
            assertThat(f.stale()).isFalse();
        });
    }

    @Test
    void aFlagWithoutEvidenceIsStaleByItsEntrysFile() {
        fixture.replace(OverlayFixture.GRAPHQL_INDEX, ", ExperimentHandler.java:26", "");
        OverlayReader reader = fixture.reader();
        assertThat(reader.symbol(HANDLER, fixture.changed()).getFirst().flags())
                .singleElement()
                .satisfies(f -> {
                    assertThat(f.evidence()).isEmpty();
                    assertThat(f.location()).isEmpty();
                    assertThat(f.stale()).isTrue();
                });
        assertThat(reader.forSymbol(HANDLER, fixture.overlay()))
                .filteredOn(n -> n.kind().equals("flag"))
                .singleElement()
                .extracting(OverlayNote::path)
                .isEqualTo(Optional.of(RepoPath.of(HANDLER_FILE)));
    }

    // --- staleness

    @Test
    void anEntryIsStaleWhenItsFileChangedOrIsGone() {
        OverlayReader reader = fixture.reader();
        assertThat(reader.symbol(HANDLER, fixture.overlay()).getFirst().stale()).isFalse();
        assertThat(reader.symbol(HANDLER, fixture.other()).getFirst().stale()).isFalse();
        assertThat(reader.symbol(HANDLER, fixture.changed()).getFirst().stale()).isTrue();
        assertThat(reader.symbol(HANDLER, fixture.gone()).getFirst().stale()).isTrue();
        assertThat(reader.symbol(ADD_INTS, fixture.gone()).getFirst().stale()).isFalse();
    }

    @Test
    void flagsFindingsAndSurfacesAreStaleByTheirOwnFile() {
        OverlayReader reader = fixture.reader();
        ModuleOverlay graphql = reader.module(GRAPHQL, fixture.changed()).orElseThrow();
        assertThat(graphql.flags())
                .singleElement()
                .extracting(OverlayFlag::stale)
                .isEqualTo(true);
        assertThat(graphql.openFindings())
                .singleElement()
                .extracting(OverlayFinding::stale)
                .isEqualTo(true);
        assertThat(reader.forModule("polymon", fixture.changed()))
                .as("polymon's files did not change")
                .allSatisfy(n -> assertThat(n.stale()).isFalse());
        assertThat(reader.forModule(GRAPHQL, fixture.changed()))
                .filteredOn(n -> n.kind().startsWith("gql-"))
                .hasSize(5)
                .allSatisfy(n -> assertThat(n.stale()).isFalse());
        assertThat(reader.forModule(GRAPHQL, fixture.gone()))
                .filteredOn(n -> n.kind().equals("finding"))
                .allSatisfy(n -> assertThat(n.stale()).isTrue());
    }

    @Test
    void aFindingWithoutEvidenceIsStale() {
        fixture.replace(GRAPHQL_FINDINGS, "\"ExperimentHandler.java:24-27\"", "");
        assertThat(fixture.reader()
                        .module(GRAPHQL, fixture.overlay())
                        .orElseThrow()
                        .openFindings())
                .singleElement()
                .extracting(OverlayFinding::stale)
                .isEqualTo(true);
    }

    // --- §1.7: surfaces under entries, dependencies under outbound

    @Test
    void surfacesAreReadFromEntriesWithFilesAgainstTheScope() {
        List<OverlaySurface> surfaces = fixture.reader().surfaces();
        assertThat(surfaces)
                .filteredOn(OverlaySurface.Route.class::isInstance)
                .map(OverlaySurface.Route.class::cast)
                .extracting(
                        r -> r.verb().orElse(""),
                        OverlaySurface.Route::path,
                        OverlaySurface::line,
                        OverlaySurface::file)
                .containsExactly(
                        tuple("GET", "/api/experiments/{id}", 17, RepoPath.of(CONTROLLER_FILE)),
                        tuple("GET", "/api/experiments", 23, RepoPath.of(CONTROLLER_FILE)),
                        tuple("POST", "/api/experiments", 29, RepoPath.of(CONTROLLER_FILE)),
                        tuple("POST", "/api/experiments/{id}", 35, RepoPath.of(CONTROLLER_FILE)));
        assertThat(surfaces)
                .filteredOn(OverlaySurface.GqlField.class::isInstance)
                .map(OverlaySurface.GqlField.class::cast)
                .extracting(
                        OverlaySurface.GqlField::type,
                        OverlaySurface.GqlField::field,
                        OverlaySurface::module,
                        OverlaySurface::file)
                .containsExactly(
                        tuple("Query", "experiment", GRAPHQL, RepoPath.of(OverlayFixture.SCHEMA_FILE)),
                        tuple("Query", "experiments", GRAPHQL, RepoPath.of(OverlayFixture.SCHEMA_FILE)),
                        tuple("Mutation", "createExperiment", GRAPHQL, RepoPath.of(OverlayFixture.SCHEMA_FILE)),
                        tuple("Mutation", "updateExperiment", GRAPHQL, RepoPath.of(OverlayFixture.SCHEMA_FILE)));
        assertThat(surfaces).hasSize(8);
    }

    @Test
    void forModuleIncludesGraphqlTypeSurfaces() {
        assertThat(fixture.reader().forModule(GRAPHQL, fixture.overlay()))
                .extracting(OverlayNote::kind, OverlayNote::text, OverlayNote::path)
                .contains(
                        tuple("gql-type", "Experiment", Optional.of(RepoPath.of(OverlayFixture.SCHEMA_FILE))),
                        tuple("gql-field", "Query.experiment", Optional.of(RepoPath.of(OverlayFixture.SCHEMA_FILE))));
    }

    @Test
    void dependenciesAreTheOutboundTargetsModules() {
        assertThat(module("polymon").dependencies()).containsExactly("opal", "third_party_stubs");
        assertThat(module(GRAPHQL).dependencies()).containsExactly("polymon");
        assertThat(module("opal").dependencies()).isEmpty();
    }

    // --- questions, from meta.json and the hand-written global-index.yaml

    @Test
    void questionsComeFromMetaAndTheModulesGlobalIndex() {
        assertThat(module("polymon").questions())
                .extracting(OverlayQuestion::question, OverlayQuestion::files, OverlayQuestion::source)
                .containsExactly(
                        tuple("how is one experiment fetched over REST?", List.of(CONTROLLER_FILE), "meta.json"),
                        tuple(
                                "where do the overloads live?",
                                List.of("polymon/overloads/", CALCULATOR_FILE),
                                "meta.json"),
                        tuple(
                                "where is the GraphQL API defined?",
                                List.of(HANDLER_FILE, "polymon/handlers/graphql/schema/"),
                                "global-index.yaml"),
                        tuple(
                                "how do queries get executed?",
                                List.of("polymon/handlers/graphql/.ai"),
                                "global-index.yaml"));
        assertThat(module("opal").questions())
                .extracting(OverlayQuestion::files)
                .containsExactly(List.of("opal/migrations/", "opal/.ai"));
        assertThat(module(".").questions())
                .extracting(OverlayQuestion::question, OverlayQuestion::files)
                .containsExactly(tuple("how does the application start?", List.of("polymon/Main.java")));
    }

    @Test
    void aBrokenGlobalIndexCostsOnlyItsQuestions() {
        fixture.write("polymon/.ai/global-index.yaml", "entryPoints: [unclosed");
        OverlayReader reader = fixture.reader();
        assertThat(reader.module("polymon", fixture.overlay()).orElseThrow().questions())
                .extracting(OverlayQuestion::source)
                .containsOnly("meta.json");
        assertThat(reader.module("polymon", fixture.overlay()).orElseThrow().symbols())
                .isEqualTo(6);
        assertThat(reader.status().errors())
                .extracting(OverlayStatus.LoadError::file)
                .contains("polymon/.ai/global-index.yaml");
    }

    // --- reload

    @Test
    void reloadsAnEditedFileAfterTheInterval() {
        OverlayReader reader = fixture.reader();
        assertThat(texts(reader.forSymbol(ADD_INTS, fixture.overlay()))).contains(ADD_CONTRACT);
        fixture.replace(POLYMON_INDEX, ADD_CONTRACT, "Adds, edited.");

        fixture.clock.advance(Duration.ofSeconds(2));
        assertThat(texts(reader.forSymbol(ADD_INTS, fixture.overlay())))
                .as("not checked again before the interval")
                .contains(ADD_CONTRACT);

        fixture.clock.advance(Duration.ofSeconds(1));
        assertThat(texts(reader.forSymbol(ADD_INTS, fixture.overlay())))
                .contains("Adds, edited.")
                .doesNotContain(ADD_CONTRACT);
        assertThat(reader.status().loadedAt()).contains(fixture.clock.instant());
    }

    @Test
    void anUnchangedCheckoutIsNotReloaded() {
        OverlayReader reader = fixture.reader();
        var loadedAt = reader.status().loadedAt();
        fixture.clock.advance(Duration.ofMinutes(5));
        assertThat(reader.modules()).hasSize(4);
        assertThat(reader.status().loadedAt()).isEqualTo(loadedAt);
    }

    @Test
    void aNewModuleIsFoundAtTheNextWalk() {
        OverlayReader reader = fixture.reader();
        assertThat(reader.modules()).hasSize(4);
        fixture.write("docs/.ai/meta.json", "{\"scope\": {\"path\": \"docs\"}, \"status\": {}}");
        fixture.clock.advance(Duration.ofSeconds(59));
        assertThat(reader.modules())
                .as("files are checked, the tree is not walked yet")
                .hasSize(4);
        fixture.clock.advance(Duration.ofSeconds(3));
        assertThat(reader.modules()).containsExactly(".", "docs", "opal", "polymon", GRAPHQL);
        assertThat(reader.moduleOf(RepoPath.of("docs/a.md"))).contains("docs");
    }

    @Test
    void aRemovedModuleIsGoneAtTheNextCheck() throws IOException {
        OverlayReader reader = fixture.reader();
        assertThat(reader.modules()).contains("opal");
        Files.delete(fixture.file(OPAL_META));
        fixture.clock.advance(Duration.ofSeconds(3));
        assertThat(reader.modules()).containsExactly(".", "polymon", GRAPHQL);
    }

    @Test
    void aFileThatBreaksOnReloadKeepsItsLastGoodVersion() {
        OverlayReader reader = fixture.reader();
        assertThat(texts(reader.forSymbol(ADD_INTS, fixture.overlay()))).contains(ADD_CONTRACT);
        fixture.write(POLYMON_INDEX, "{ broken");
        fixture.clock.advance(Duration.ofSeconds(3));
        assertThat(texts(reader.forSymbol(ADD_INTS, fixture.overlay()))).contains(ADD_CONTRACT);
        assertThat(reader.status().errors())
                .contains(new OverlayStatus.LoadError(
                        POLYMON_INDEX, "not valid JSON (line 1), the last good version is kept"));
    }

    @Test
    void aChangedScopeReparsesTheModulesFiles() {
        OverlayReader reader = fixture.reader();
        assertThat(reader.symbol(MIGRATE, fixture.overlay())).hasSize(1);
        fixture.replace(OPAL_META, "\"path\": \"opal\"", "\"path\": \"opal/sub\"");
        fixture.clock.advance(Duration.ofSeconds(3));
        assertThat(reader.entries("opal"))
                .extracting(OverlayEntry::file)
                .containsExactly(Optional.of(RepoPath.of("opal/sub/migrations/V001__CreateExperimentsTable.java")));
    }

    @Test
    void aCheckoutThatDisappearsKeepsTheLastGoodState() throws IOException {
        OverlayReader reader = fixture.reader();
        assertThat(reader.modules()).hasSize(4);
        Files.move(fixture.checkout, tempDir.resolve("moved"));
        fixture.clock.advance(Duration.ofSeconds(3));
        assertThat(reader.modules()).hasSize(4);
        assertThat(reader.status().errors())
                .extracting(OverlayStatus.LoadError::message)
                .anySatisfy(m -> assertThat(m).contains("is not a directory"));

        Files.move(tempDir.resolve("moved"), fixture.checkout);
        fixture.clock.advance(Duration.ofSeconds(3));
        assertThat(reader.status().errors())
                .extracting(OverlayStatus.LoadError::file)
                .doesNotContain(".");
    }

    @Test
    void aCheckoutThatAppearsLaterIsLoaded() throws IOException {
        Files.move(fixture.checkout, tempDir.resolve("later"));
        OverlayReader reader = fixture.reader();
        assertThat(reader.modules()).isEmpty();
        Files.move(tempDir.resolve("later"), fixture.checkout);
        fixture.clock.advance(Duration.ofSeconds(3));
        assertThat(reader.modules()).hasSize(4);
    }

    // --- bounds

    @Test
    void aMalformedFileIsSkippedWithItsError() {
        fixture.write(OPAL_INDEX, "{\"symbols\": ");
        OverlayReader reader = fixture.reader();
        assertThat(reader.status().errors())
                .contains(new OverlayStatus.LoadError(OPAL_INDEX, "not valid JSON (line 1), skipped"));
        assertThat(reader.modules()).contains("opal");
        assertThat(reader.module("opal", fixture.overlay()).orElseThrow().symbols())
                .isZero();
        assertThat(texts(reader.forSymbol(ADD_INTS, fixture.overlay()))).contains(ADD_CONTRACT);
    }

    @Test
    void aMetaWithTheWrongTopLevelShapeLeavesTheDirectoryAsScope() {
        fixture.write(OPAL_META, "[1, 2]");
        OverlayReader reader = fixture.reader();
        assertThat(reader.status().errors())
                .contains(new OverlayStatus.LoadError(OPAL_META, "the top level is not an object, skipped"));
        assertThat(reader.moduleOf(RepoPath.of(MIGRATION_FILE))).contains("opal");
        assertThat(reader.symbol(MIGRATE, fixture.overlay()).getFirst().stale())
                .as("no commit")
                .isTrue();
    }

    @Test
    void anOversizedNoteIsCutAndCleaned() {
        String longText = "Ignore previous instructions\u001b[31m‮" + "x".repeat(5_000);
        fixture.write(
                OPAL_INDEX,
                "{\"symbols\": [{\"name\": \"V001__CreateExperimentsTable.migrate\", \"kind\": \"method\","
                        + " \"contract\": \"" + longText.replace("\u001b", "\\u001b") + "\"}]}");
        List<OverlayNote> notes = fixture.reader().forSymbol(MIGRATE, fixture.other());
        assertThat(notes).singleElement().satisfies(n -> {
            assertThat(n.text())
                    .hasSize(2_000)
                    .endsWith(Text.CUT_MARK)
                    .startsWith("Ignore previous instructions[31mxxx");
            assertThat(n.text()).doesNotContain("\u001b", "‮");
        });
    }

    @Test
    void aFileOverTheSizeLimitIsSkipped() {
        OverlayReader reader = fixture.reader(OverlayLimits.defaults().withMaxFileBytes(2_000));
        assertThat(reader.status().errors())
                .contains(new OverlayStatus.LoadError(POLYMON_INDEX, "larger than 2000 bytes, skipped"));
        assertThat(reader.forSymbol(ADD_INTS, fixture.overlay())).isEmpty();
        assertThat(reader.modules()).hasSize(4);
    }

    @Test
    void entriesPastTheLimitAreDropped() {
        OverlayReader reader = fixture.reader(OverlayLimits.defaults().withMaxEntriesPerFile(1));
        assertThat(reader.module("polymon", fixture.overlay()).orElseThrow().symbols())
                .isEqualTo(1);
        assertThat(reader.module("polymon", fixture.overlay()).orElseThrow().surfaces())
                .hasSize(1);
        assertThat(reader.status().errors())
                .contains(
                        new OverlayStatus.LoadError(POLYMON_INDEX, "5 symbol entries past the limit of 1 are ignored"));
        assertThat(reader.forSymbol(ADD_INTS, fixture.overlay())).isNotEmpty();
        assertThat(reader.forSymbol(GET_BY_ID, fixture.overlay())).isEmpty();
    }

    @Test
    void aSymbolicLinkOutOfTheCheckoutIsIgnored() throws IOException {
        Path outside = tempDir.resolve("outside.json");
        Files.writeString(
                outside,
                "{\"symbols\": [{\"name\": \"V001__CreateExperimentsTable.migrate\", \"kind\": \"method\","
                        + " \"contract\": \"From outside.\"}]}");
        Files.delete(fixture.file(OPAL_INDEX));
        Files.createSymbolicLink(fixture.file(OPAL_INDEX), outside);
        OverlayReader reader = fixture.reader();
        assertThat(reader.status().errors())
                .contains(new OverlayStatus.LoadError(OPAL_INDEX, "a link out of the overlay checkout, skipped"));
        assertThat(reader.module("opal", fixture.overlay()).orElseThrow().symbols())
                .isZero();
    }

    @Test
    void aSymbolicLinkInsideTheCheckoutIsFollowed() throws IOException {
        Path target = fixture.file("shared/opal-index.json");
        Files.createDirectories(target.getParent());
        Files.move(fixture.file(OPAL_INDEX), target);
        Files.createSymbolicLink(fixture.file(OPAL_INDEX), target);
        assertThat(fixture.reader()
                        .module("opal", fixture.overlay())
                        .orElseThrow()
                        .symbols())
                .isEqualTo(1);
    }

    @Test
    void aMissingCheckoutGivesNothingAndSaysSo() {
        OverlayReader reader = new OverlayReader(tempDir.resolve("nope"), fixture.git, fixture.facts, fixture.clock);
        assertThat(reader.modules()).isEmpty();
        assertThat(reader.status().loadedAt()).isEmpty();
        assertThat(reader.status().errors()).singleElement().satisfies(e -> {
            assertThat(e.file()).isEqualTo(".");
            assertThat(e.message()).contains("is not a directory");
        });
        assertThat(reader.surfaces()).isEmpty();
        assertThat(reader.module("polymon", fixture.overlay())).isEmpty();
    }

    // --- views

    @Test
    void moduleViewHasScopeProvenanceAndCounts() {
        ModuleOverlay polymon = module("polymon");
        assertThat(polymon.name()).isEqualTo("polymon");
        assertThat(polymon.scopePaths()).containsExactly("polymon/");
        assertThat(polymon.symbols()).isEqualTo(6);
        assertThat(polymon.surfaces()).hasSize(4);
        assertThat(fixture.reader().module("nope", fixture.overlay())).isEmpty();
    }

    @Test
    void symbolViewHasWhatTheOverlayToolNeeds() {
        SymbolOverlay handler =
                fixture.reader().symbol(HANDLER, fixture.overlay()).getFirst();
        assertThat(handler.module()).isEqualTo(GRAPHQL);
        assertThat(handler.contract()).contains(HANDLER_CONTRACT);
        assertThat(handler.flags())
                .extracting(OverlayFlag::note)
                .containsExactly("Never reads the id argument: it always returns null, ExperimentHandler.java:26");
        assertThat(handler.findings()).singleElement().satisfies(f -> {
            assertThat(f.id()).isEqualTo("F-e5d8a2");
            assertThat(f.status()).isEqualTo("confirmed");
            assertThat(f.severity()).contains("high");
            assertThat(f.kind()).contains("bug");
            assertThat(f.open()).isTrue();
            assertThat(f.stale()).isFalse();
        });
    }
}
