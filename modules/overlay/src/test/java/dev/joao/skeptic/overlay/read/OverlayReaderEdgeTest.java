package dev.joao.skeptic.overlay.read;

import static dev.joao.skeptic.core.testing.OverlayQueryContract.ADD_DOUBLES;
import static dev.joao.skeptic.core.testing.OverlayQueryContract.ADD_INTS;
import static dev.joao.skeptic.core.testing.OverlayQueryContract.CALCULATOR_FILE;
import static dev.joao.skeptic.core.testing.OverlayQueryContract.HANDLER;
import static dev.joao.skeptic.overlay.read.OverlayFixture.GRAPHQL;
import static dev.joao.skeptic.overlay.read.OverlayFixture.GRAPHQL_META;
import static dev.joao.skeptic.overlay.read.OverlayFixture.OPAL_META;
import static dev.joao.skeptic.overlay.read.OverlayFixture.POLYMON_FINDINGS;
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

/** Cases from the wave UXa review of the overlay reader (OVL1-1 to OVL1-11), in the real format. */
class OverlayReaderEdgeTest {
    @TempDir
    Path tempDir;

    private OverlayFixture fixture;

    @BeforeEach
    void setUp() {
        fixture = new OverlayFixture(tempDir);
    }

    // --- OVL1-1: evidence is cut and parsed in linear time, and nothing heavy runs under the reader's lock

    @Test
    void aHugeEvidenceStringLoadsInLinearTime() {
        fixture.write(POLYMON_FINDINGS, """
                {"findings": [{"id": "F-1", "status": "reported", "summary": "Long evidence.",
                  "evidence": ["%s"]}]}
                """.formatted("a:".repeat(300_000)));
        OverlayReader reader = fixture.reader();

        List<String> modules = assertTimeoutPreemptively(Duration.ofSeconds(10), reader::modules);

        assertThat(modules).contains("polymon");
        assertThat(reader.module("polymon", fixture.overlay()).orElseThrow().openFindings())
                .singleElement()
                .satisfies(f -> assertThat(f.evidence()).isEmpty());
        assertThat(reader.status().errors())
                .contains(new OverlayStatus.LoadError(
                        POLYMON_FINDINGS, "1 evidence items that are not file:line are ignored: F-1"));
    }

    @Test
    void evidencePastTheCutIsNotParsed() {
        fixture.write(POLYMON_FINDINGS, """
                {"findings": [{"id": "F-1", "status": "reported", "summary": "Late evidence.",
                  "evidence": ["%srest/ExperimentController.java:19", "rest/A.java:3"]}]}
                """.formatted("x".repeat(2_000)));

        OverlayFinding finding = fixture.reader()
                .module("polymon", fixture.overlay())
                .orElseThrow()
                .openFindings()
                .getFirst();

        assertThat(finding.evidence()).extracting(e -> e.file().value()).containsExactly("polymon/rest/A.java");
    }

    @Test
    void aQueryDoesNotWaitForAReloadInProgress() throws InterruptedException, IOException {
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
        assertThat(reader.modules()).hasSize(4);

        block.set(true);
        Files.delete(fixture.file(OPAL_META));
        fixture.clock.advance(Duration.ofSeconds(3));
        Thread reloading = new Thread(reader::status);
        reloading.start();
        try {
            assertThat(inReload.await(60, TimeUnit.SECONDS)).isTrue();
            fixture.clock.advance(Duration.ofSeconds(3));

            List<String> during = assertTimeoutPreemptively(Duration.ofSeconds(10), reader::modules);

            assertThat(during).as("the last state, while the reload runs").hasSize(4);
        } finally {
            release.countDown();
            reloading.join(60_000);
        }
        assertThat(reader.modules()).containsExactly(".", "polymon", GRAPHQL);
    }

    // --- OVL1-2: total bounds, and one module per directory

    @Test
    void anAiDirectoryLinkedToAnotherModulesIsNoModule() throws IOException {
        Files.createDirectories(fixture.file("alias"));
        Files.createSymbolicLink(fixture.file("alias/.ai"), fixture.file("polymon/.ai"));
        OverlayReader reader = fixture.reader();

        assertThat(reader.modules()).doesNotContain("alias");
        assertThat(reader.module("polymon", fixture.overlay()).orElseThrow().symbols())
                .isEqualTo(6);
    }

    @Test
    void aFileLinkedToAnotherModulesIsNotParsedTwice() throws IOException {
        Files.delete(fixture.file("opal/.ai/findings.json"));
        Files.createSymbolicLink(fixture.file("opal/.ai/findings.json"), fixture.file(POLYMON_FINDINGS));
        OverlayReader reader = fixture.reader();

        assertThat(reader.module("opal", fixture.overlay()).orElseThrow().openFindings())
                .hasSize(2);
        assertThat(reader.module("polymon", fixture.overlay()).orElseThrow().openFindings())
                .as("opal comes first in path order and read the file")
                .isEmpty();
        assertThat(reader.status().errors())
                .contains(new OverlayStatus.LoadError(
                        POLYMON_FINDINGS, "the same file as opal/.ai/findings.json, skipped"));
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
        assertThat(reader.modules()).hasSize(4);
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
        fixture.replace(
                GRAPHQL_META, OverlayFixture.SOURCE_HASH, fixture.changed().hex());
        OverlayReader reader = fixture.reader();

        assertThat(reader.overlayCommit()).contains(fixture.overlay());
        assertThat(reader.forSymbol(HANDLER, fixture.overlay()))
                .as("the handler's module was written at the commit that edited it, its finding at its own")
                .extracting(OverlayNote::kind, OverlayNote::stale)
                .containsExactly(
                        org.assertj.core.api.Assertions.tuple("contract", true),
                        org.assertj.core.api.Assertions.tuple("logic", true),
                        org.assertj.core.api.Assertions.tuple("flag", true),
                        org.assertj.core.api.Assertions.tuple("finding", false));
        assertThat(reader.forSymbol(HANDLER, fixture.changed()))
                .isNotEmpty()
                .allSatisfy(n -> assertThat(n.stale()).isFalse());
        assertThat(reader.forSymbol(ADD_INTS, fixture.overlay()))
                .allSatisfy(n -> assertThat(n.stale()).isFalse());
    }

    @Test
    void aModuleWithoutAUsableSourceHashIsStale() {
        fixture.replace(GRAPHQL_META, OverlayFixture.SOURCE_HASH, "not-a-hash");
        fixture.replace(OverlayFixture.GRAPHQL_FINDINGS, OverlayFixture.SOURCE_HASH, "not-a-hash");
        OverlayReader reader = fixture.reader();

        assertThat(reader.overlayCommit()).contains(fixture.overlay());
        assertThat(reader.forSymbol(HANDLER, fixture.overlay()))
                .isNotEmpty()
                .filteredOn(n -> !n.kind().equals("finding"))
                .allSatisfy(n -> assertThat(n.stale()).isTrue());
        assertThat(reader.forModule(GRAPHQL, fixture.overlay()))
                .isNotEmpty()
                .allSatisfy(n -> assertThat(n.stale()).isTrue());
        assertThat(reader.forSymbol(ADD_INTS, fixture.overlay()))
                .allSatisfy(n -> assertThat(n.stale()).isFalse());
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
        assertThat(resolved)
                .as("modules and findings share one hash")
                .containsExactly(OverlayFixture.SOURCE_HASH + "^{commit}");
    }

    // --- OVL1-8: a clock that went back

    @Test
    void aClockSetBackStillReloadsAfterTheInterval() throws IOException {
        OverlayReader reader = fixture.reader();
        assertThat(reader.modules()).hasSize(4);

        fixture.clock.advance(Duration.ofHours(-1));
        assertThat(reader.modules()).hasSize(4);
        Files.delete(fixture.file(OPAL_META));
        fixture.clock.advance(Duration.ofSeconds(3));

        assertThat(reader.modules()).doesNotContain("opal");
    }

    // --- OVL1-9: YAML aliases

    @Test
    void aYamlAliasFailsTheGlobalIndexOnly() {
        fixture.write("polymon/.ai/global-index.yaml", """
                base: &base polymon/
                entryPoints:
                  "where?":
                    - *base
                """);
        OverlayReader reader = fixture.reader();

        assertThat(reader.modules()).contains("polymon");
        assertThat(reader.module("polymon", fixture.overlay()).orElseThrow().questions())
                .extracting(OverlayQuestion::source)
                .containsOnly("meta.json");
        assertThat(reader.status().errors())
                .contains(new OverlayStatus.LoadError(
                        "polymon/.ai/global-index.yaml", "aliases are not supported, skipped"));
    }

    @Test
    void anAnchorWithoutAliasIsFine() {
        fixture.write(
                "polymon/.ai/global-index.yaml", "entryPoints: &questions\n  \"where?\":\n    - polymon/Main.java\n");

        assertThat(fixture.reader()
                        .module("polymon", fixture.overlay())
                        .orElseThrow()
                        .questions())
                .extracting(OverlayQuestion::question)
                .contains("where?");
    }

    // --- OVL1-10: a finding cited on one overload

    @Test
    void aFindingOnOneOverloadIsNotShownOnTheOthers() {
        fixture.write(POLYMON_FINDINGS, """
                {"findings": [{"id": "F-add", "status": "reported", "summary": "Overflows.",
                  "evidence": ["overloads/Calculator.java:6"]}]}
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
                {"entries": [{"kind": "contract", "name": "fake", "file": "A.java", "line": 1},
                             {"kind": "gql-type", "name": "Experiment", "file": "A.graphqls", "line": 2}]}
                """);
        OverlayReader reader = fixture.reader();

        assertThat(reader.forModule("opal", fixture.overlay()))
                .extracting(OverlayNote::kind, OverlayNote::text)
                .containsExactly(org.assertj.core.api.Assertions.tuple("gql-type", "Experiment"));
        assertThat(reader.status().errors())
                .contains(new OverlayStatus.LoadError(
                        "opal/.ai/surfaces.json", "1 surfaces of an unknown kind are ignored: contract"));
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
