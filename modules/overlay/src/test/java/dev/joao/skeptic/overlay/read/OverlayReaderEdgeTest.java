package dev.joao.skeptic.overlay.read;

import static dev.joao.skeptic.core.testing.OverlayQueryContract.ADD_DOUBLES;
import static dev.joao.skeptic.core.testing.OverlayQueryContract.ADD_INTS;
import static dev.joao.skeptic.core.testing.OverlayQueryContract.CALCULATOR_FILE;
import static dev.joao.skeptic.core.testing.OverlayQueryContract.HANDLER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.overlay.OverlayNote;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Cases from the wave UXa review of the overlay reader (OVL1-1 to OVL1-11). */
class OverlayReaderEdgeTest {
    private static final String POLYMON_INDEX = "polymon/.ai/index.json";
    private static final String POLYMON_FINDINGS = "polymon/.ai/findings.json";
    private static final String GRAPHQL_META = "polymon/handlers/graphql/.ai/meta.json";

    @TempDir
    Path tempDir;

    private OverlayFixture fixture;

    @BeforeEach
    void setUp() {
        fixture = new OverlayFixture(tempDir);
    }

    // --- OVL1-1: evidence is cut and matched in linear time, and nothing heavy runs under the reader's lock

    @Test
    void aHugeEvidenceStringLoadsInLinearTime() {
        fixture.write(POLYMON_FINDINGS, """
                {"findings": [{"id": "F-1", "status": "reported", "summary": "Long evidence.",
                  "evidence": ["%s"]}]}
                """.formatted("a".repeat(300_000)));
        OverlayReader reader = fixture.reader();

        // A backtracking search over the uncut string took minutes here
        List<String> modules = assertTimeoutPreemptively(Duration.ofSeconds(10), reader::modules);

        assertThat(modules).contains("polymon");
        assertThat(reader.module("polymon", fixture.overlay()).orElseThrow().openFindings())
                .singleElement()
                .satisfies(f -> assertThat(f.evidence()).isEmpty());
    }

    @Test
    void evidencePastTheCutIsNotLookedFor() {
        fixture.write(POLYMON_FINDINGS, """
                {"findings": [{"id": "F-1", "status": "reported", "summary": "Late evidence.",
                  "evidence": ["%s polymon/rest/ExperimentController.java:19", "near polymon/rest/A.java:3"]}]}
                """.formatted("x".repeat(2_000)));

        OverlayFinding finding = fixture.reader()
                .module("polymon", fixture.overlay())
                .orElseThrow()
                .openFindings()
                .getFirst();

        assertThat(finding.evidence()).extracting(e -> e.file().value()).containsExactly("polymon/rest/A.java");
    }

    @Test
    void aQueryDoesNotWaitForAReloadInProgress() throws InterruptedException {
        AtomicBoolean block = new AtomicBoolean();
        CountDownLatch inReload = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        GitObjects git = proxy(fixture.objects, (method, args) -> {
            if (method.equals("resolve") && block.get()) {
                inReload.countDown();
                release.await(60, TimeUnit.SECONDS);
            }
        });
        OverlayReader reader = new OverlayReader(fixture.checkout, git, fixture.facts, fixture.clock);
        assertThat(reader.modules()).hasSize(3);

        block.set(true);
        fixture.write("global-index.yaml", "modules:\n  - name: opal\n    scopePath: opal/\n");
        fixture.clock.advance(Duration.ofSeconds(3));
        Thread reloading = new Thread(reader::status);
        reloading.start();
        try {
            assertThat(inReload.await(60, TimeUnit.SECONDS)).isTrue();
            fixture.clock.advance(Duration.ofSeconds(3));

            List<String> during = assertTimeoutPreemptively(Duration.ofSeconds(10), reader::modules);

            assertThat(during).as("the last state, while the reload runs").hasSize(3);
        } finally {
            release.countDown();
            reloading.join(60_000);
        }
        assertThat(reader.modules()).containsExactly("opal");
    }

    // --- OVL1-2: a total bound, and one directory per module

    @Test
    void aSecondModuleNamingTheSameDirectoryIsRefused() {
        StringBuilder index = new StringBuilder("modules:\n  - name: polymon\n    scopePath: polymon/\n");
        for (int i = 0; i < 50; i++) {
            index.append("  - name: copy")
                    .append(i)
                    .append("\n    scopePath: copy")
                    .append(i)
                    .append("/\n")
                    .append("    dir: polymon\n");
        }
        fixture.write("global-index.yaml", index.toString());
        OverlayReader reader = fixture.reader();

        assertThat(reader.modules()).containsExactly("polymon");
        assertThat(reader.status().errors())
                .filteredOn(e -> e.message().contains("directory"))
                .singleElement()
                .satisfies(e -> assertThat(e.message()).startsWith("50 modules").contains("copy0"));
    }

    @Test
    void aDirectoryLinkedToAnotherModulesIsNotParsedTwice() throws IOException {
        Files.createSymbolicLink(fixture.file("alias"), fixture.file("polymon"));
        fixture.write(
                "global-index.yaml",
                "modules:\n  - name: polymon\n    scopePath: polymon/\n  - name: alias\n    scopePath: alias/\n");
        OverlayReader reader = fixture.reader();

        assertThat(reader.module("alias", fixture.overlay()).orElseThrow().symbols())
                .isZero();
        assertThat(reader.module("polymon", fixture.overlay()).orElseThrow().symbols())
                .isEqualTo(3);
        assertThat(reader.status().errors())
                .anySatisfy(e -> assertThat(e.file()).isEqualTo("alias/.ai/index.json"))
                .anySatisfy(e -> assertThat(e.message()).contains("the same file as polymon/.ai/index.json"));
    }

    @Test
    void filesPastTheTotalEntryBoundAreSkipped() {
        OverlayReader reader = fixture.reader(OverlayLimits.defaults().withMaxTotalEntries(4));

        assertThat(reader.status().errors())
                .anySatisfy(e -> assertThat(e.message()).contains("past the total of 4 entries"));
        int entries = 0;
        for (String m : reader.modules()) {
            entries += reader.module(m, fixture.overlay()).orElseThrow().symbols();
        }
        assertThat(entries).isLessThanOrEqualTo(4);
    }

    @Test
    void filesPastTheTotalByteBoundAreSkipped() {
        OverlayReader reader = fixture.reader(OverlayLimits.defaults().withMaxTotalBytes(1_500));

        assertThat(reader.status().errors())
                .anySatisfy(e -> assertThat(e.message()).contains("past the total of 1500 bytes"));
        assertThat(reader.modules()).hasSize(3);
    }

    // --- OVL1-3: a long symbol id

    @Test
    void aVeryLongSymbolIdHasNoNotesAndNoStackOverflow() {
        SymbolId deep = SymbolId.of("a.".repeat(5_000) + "B#m()");
        OverlayReader reader = fixture.reader();

        assertThat(reader.forSymbol(deep, fixture.overlay())).isEmpty();
        assertThat(reader.symbol(deep, fixture.overlay())).isEmpty();
    }

    // --- OVL1-4: staleness per module's own sourceHash

    @Test
    void aModuleIsStaleAgainstItsOwnSourceHash() {
        fixture.write(
                GRAPHQL_META,
                fixture.read(GRAPHQL_META)
                        .replace(OverlayFixture.SOURCE_HASH, fixture.changed().hex()));
        OverlayReader reader = fixture.reader();

        assertThat(reader.overlayCommit()).contains(fixture.overlay());
        assertThat(reader.forSymbol(HANDLER, fixture.overlay()))
                .as("the handler's module was written at the commit that edited it")
                .isNotEmpty()
                .allSatisfy(n -> assertThat(n.stale()).isTrue());
        assertThat(reader.forSymbol(HANDLER, fixture.changed()))
                .isNotEmpty()
                .allSatisfy(n -> assertThat(n.stale()).isFalse());
        assertThat(reader.forSymbol(ADD_INTS, fixture.overlay()))
                .allSatisfy(n -> assertThat(n.stale()).isFalse());
    }

    @Test
    void aModuleWithoutAUsableSourceHashIsStale() {
        fixture.write(GRAPHQL_META, fixture.read(GRAPHQL_META).replace(OverlayFixture.SOURCE_HASH, "not-a-hash"));
        OverlayReader reader = fixture.reader();

        assertThat(reader.overlayCommit()).contains(fixture.overlay());
        assertThat(reader.forSymbol(HANDLER, fixture.overlay()))
                .isNotEmpty()
                .allSatisfy(n -> assertThat(n.stale()).isTrue());
        assertThat(reader.forModule("polymon-graphql", fixture.overlay()))
                .isNotEmpty()
                .allSatisfy(n -> assertThat(n.stale()).isTrue());
        assertThat(reader.forSymbol(ADD_INTS, fixture.overlay()))
                .allSatisfy(n -> assertThat(n.stale()).isFalse());
    }

    // --- OVL1-5 is in OverlayLoaderTest. OVL1-6: the global index's errors are counted

    @Test
    void manyBadModulesGiveOneErrorPerKind() {
        StringBuilder index = new StringBuilder("modules:\n");
        for (int i = 0; i < 2_000; i++) {
            index.append("  - scopePath: x").append(i).append("/\n");
            index.append("  - name: noscope").append(i).append("\n");
            index.append("  - name: opal\n    scopePath: opal/\n");
        }
        fixture.write("global-index.yaml", index.toString());
        OverlayReader reader = fixture.reader();

        assertThat(reader.modules()).containsExactly("opal");
        assertThat(reader.status().errors())
                .filteredOn(e -> e.file().equals("global-index.yaml"))
                .hasSize(3)
                .extracting(OverlayStatus.LoadError::message)
                .anySatisfy(m -> assertThat(m).startsWith("2000 modules without a name"))
                .anySatisfy(m -> assertThat(m).startsWith("2000 modules without a usable scope path"))
                .anySatisfy(m -> assertThat(m).startsWith("1999 modules listed twice"));
    }

    // --- OVL1-7: each distinct hash resolved once, as a commit

    @Test
    void eachDistinctSourceHashIsResolvedOnceAsACommit() {
        List<String> resolved = Collections.synchronizedList(new ArrayList<>());
        GitObjects git = proxy(fixture.objects, (method, args) -> {
            if (method.equals("resolve")) {
                resolved.add((String) args[0]);
            }
        });
        OverlayReader reader = new OverlayReader(fixture.checkout, git, fixture.facts, fixture.clock);

        assertThat(reader.overlayCommit()).contains(fixture.overlay());
        assertThat(resolved).containsExactly(OverlayFixture.SOURCE_HASH + "^{commit}");
    }

    // --- OVL1-8: a clock that went back

    @Test
    void aClockSetBackStillReloadsAfterTheInterval() {
        OverlayReader reader = fixture.reader();
        assertThat(reader.modules()).hasSize(3);

        fixture.clock.advance(Duration.ofHours(-1));
        assertThat(reader.modules()).hasSize(3);
        fixture.write("global-index.yaml", "modules:\n  - name: opal\n    scopePath: opal/\n");
        fixture.clock.advance(Duration.ofSeconds(3));

        assertThat(reader.modules()).containsExactly("opal");
    }

    // --- OVL1-9: YAML aliases

    @Test
    void aYamlAliasFailsTheGlobalIndex() {
        fixture.write("global-index.yaml", """
                base: &base polymon/
                modules:
                  - name: polymon
                    scopePath: *base
                """);
        OverlayReader reader = fixture.reader();

        assertThat(reader.modules()).isEmpty();
        assertThat(reader.status().errors())
                .anySatisfy(e -> assertThat(e.message()).contains("aliases are not supported"));
    }

    @Test
    void anAnchorWithoutAliasIsFine() {
        fixture.write("global-index.yaml", "modules:\n  - &first\n    name: opal\n    scopePath: opal/\n");

        assertThat(fixture.reader().modules()).containsExactly("opal");
    }

    // --- OVL1-10: a finding written for one overload

    @Test
    void aFindingForOneOverloadIsNotShownOnTheOthers() {
        fixture.write(POLYMON_FINDINGS, """
                {"findings": [{"id": "F-add", "status": "reported", "summary": "Overflows.",
                  "symbol": "io.example.polymon.overloads.Calculator#add(int,int)",
                  "evidence": [{"file": "polymon/overloads/Calculator.java", "line": 6}]}]}
                """);
        OverlayReader reader = fixture.reader();

        assertThat(reader.symbol(ADD_INTS, fixture.overlay()).getFirst().findings())
                .extracting(OverlayFinding::id)
                .containsExactly("F-add");
        assertThat(reader.symbol(ADD_DOUBLES, fixture.overlay()).getFirst().findings())
                .isEmpty();
        assertThat(reader.forSymbol(ADD_DOUBLES, fixture.overlay()))
                .extracting(OverlayNote::kind)
                .doesNotContain("finding");
    }

    // --- OVL1-11: no guess by name while the entry's file still exists

    @Test
    void noGuessByNameWhileTheEntrysFileStillHoldsCode() {
        fixture.facts
                .at(fixture.other())
                .type("io.example.polymon.overloads.Other", CALCULATOR_FILE, 1, 20)
                .method(ADD_INTS.value(), "polymon/elsewhere/Calculator.java", 5, 7);

        assertThat(fixture.reader().symbol(ADD_INTS, fixture.other())).isEmpty();
    }

    // --- surfaces

    @Test
    void aSurfaceOfAnUnknownKindIsDropped() {
        fixture.write("opal/.ai/surfaces.json", """
                {"surfaces": [{"kind": "contract", "name": "fake", "file": "opal/A.java", "line": 1},
                              {"kind": "gql-type", "name": "Experiment", "file": "opal/A.graphqls", "line": 2}]}
                """);
        OverlayReader reader = fixture.reader();

        assertThat(reader.forModule("opal", fixture.overlay()))
                .extracting(OverlayNote::kind)
                .containsExactly("gql-type");
        assertThat(reader.status().errors())
                .anySatisfy(e -> assertThat(e.message()).contains("1 surfaces of an unknown kind"));
    }

    /** What a proxy does before passing a call on. */
    @FunctionalInterface
    private interface Before {
        void accept(String method, Object[] args) throws InterruptedException;
    }

    private static GitObjects proxy(GitObjects delegate, Before before) {
        return (GitObjects) Proxy.newProxyInstance(
                OverlayReaderEdgeTest.class.getClassLoader(), new Class<?>[] {GitObjects.class}, (p, method, args) -> {
                    before.accept(method.getName(), args == null ? new Object[0] : args);
                    try {
                        return method.invoke(delegate, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }
}
