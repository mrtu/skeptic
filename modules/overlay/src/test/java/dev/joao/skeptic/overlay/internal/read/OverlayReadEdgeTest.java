package dev.joao.skeptic.overlay.internal.read;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.overlay.read.OverlayEvidence;
import dev.joao.skeptic.overlay.read.OverlayLimits;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Parser, loader, names and files: cases from the wave UXa review of the overlay reader. */
class OverlayReadEdgeTest {
    @TempDir
    Path temp;

    private final OverlayParser parser = new OverlayParser(100, 50);
    private final List<String> problems = new ArrayList<>();

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    // --- OVL1-1: evidence in linear time

    @Test
    void evidenceInAHugeStringIsFoundInLinearTime() {
        String noColon = "a".repeat(400_000);
        String manyDots = "a.b".repeat(150_000) + ":12";
        String manyColons = "x.java:".repeat(60_000);

        assertThat(assertTimeoutPreemptively(Duration.ofSeconds(5), () -> OverlayParser.evidence(noColon)))
                .isEmpty();
        assertThat(assertTimeoutPreemptively(Duration.ofSeconds(5), () -> OverlayParser.evidence(manyDots)))
                .contains(new OverlayEvidence(RepoPath.of(manyDots.substring(0, manyDots.length() - 3)), 12));
        assertThat(assertTimeoutPreemptively(Duration.ofSeconds(5), () -> OverlayParser.evidence(manyColons)))
                .isEmpty();
    }

    @Test
    void evidenceKeepsTheRulesOfTheExpressionItReplaced() {
        assertThat(OverlayParser.evidence("[a/B.java:7]")).contains(new OverlayEvidence(RepoPath.of("a/B.java"), 7));
        assertThat(OverlayParser.evidence("at\ta/B.java:7")).contains(new OverlayEvidence(RepoPath.of("a/B.java"), 7));
        assertThat(OverlayParser.evidence("a/B.java:1234567890"))
                .as("at most nine digits")
                .contains(new OverlayEvidence(RepoPath.of("a/B.java"), 123456789));
        assertThat(OverlayParser.evidence("a/B.ja-va:3"))
                .as("an extension is letters and digits")
                .isEmpty();
        assertThat(OverlayParser.evidence("a/B.:3")).isEmpty();
        assertThat(OverlayParser.evidence(".java:3")).isEmpty();
        assertThat(OverlayParser.evidence("x.y:3")).contains(new OverlayEvidence(RepoPath.of("x.y"), 3));
        assertThat(OverlayParser.evidence("a.b/c.java:4")).contains(new OverlayEvidence(RepoPath.of("a.b/c.java"), 4));
        assertThat(OverlayParser.evidence("a/B.java: 3")).isEmpty();
        assertThat(OverlayParser.evidence("a/B.java:x then c/D.md:8"))
                .contains(new OverlayEvidence(RepoPath.of("c/D.md"), 8));
        assertThat(OverlayParser.evidence("a/B.java:")).isEmpty();
        assertThat(OverlayParser.evidence("")).isEmpty();
    }

    @Test
    void findingEvidenceIsCutBeforeItIsSearched() {
        String json = """
                {"findings": [{"id": "F", "summary": "s",
                  "evidence": ["%s a/B.java:3", "%s c/D.java:4"]}]}
                """.formatted("x".repeat(2_000), "y".repeat(900));

        assertThat(parser.findings(bytes(json), problems::add).getFirst().evidence())
                .containsExactly(new OverlayEvidence(RepoPath.of("c/D.java"), 4));
    }

    // --- OVL1-6: global-index.yaml errors are counted

    @Test
    void globalIndexProblemsAreCountedPerKind() {
        StringBuilder yaml = new StringBuilder("modules:\n");
        for (int i = 0; i < 1_000; i++) {
            yaml.append("  - scopePath: s").append(i).append("/\n");
            yaml.append("  - name: n").append(i).append("\n");
        }

        assertThat(parser.globalIndex(bytes(yaml.toString()), 10, problems::add))
                .isEmpty();
        assertThat(problems)
                .containsExactly(
                        "1000 modules without a name are ignored",
                        "1000 modules without a usable scope path are ignored: n0, n1, n2, n3, n4, …");
    }

    // --- OVL1-9: YAML aliases

    @Test
    void yamlAliasesFailTheFile() {
        assertThatThrownBy(() -> parser.globalIndex(
                        bytes("x: &a polymon/\nmodules:\n  - name: p\n    scopePath: *a\n"), 10, problems::add))
                .isInstanceOf(OverlayParser.MalformedFileException.class)
                .hasMessage("aliases are not supported");
        assertThatThrownBy(() -> parser.globalIndex(
                        bytes("defaults: &d {scopePath: a/}\nmodules:\n  - <<: *d\n    name: a\n"), 10, problems::add))
                .isInstanceOf(OverlayParser.MalformedFileException.class);
    }

    // --- OVL1-3: long symbols

    @Test
    void aSymbolOverTheLimitIsNotOneAndADeepOneDoesNotOverflow() {
        String deep = "a.".repeat(5_000) + "B#m()";
        assertThat(OverlaySymbolName.parse(deep)).isEmpty();
        String atLimit = "a.".repeat(509) + "Bc#m()";
        assertThat(atLimit).hasSize(1_024);
        assertThat(OverlaySymbolName.parse(atLimit)).isPresent();
        assertThat(OverlaySymbolName.parse(atLimit + "x")).isEmpty();
    }

    @Test
    void theTypeIsCheckedSegmentBySegment() {
        assertThat(OverlaySymbolName.parse("a.b.C")).isPresent();
        assertThat(OverlaySymbolName.parse("é.ü_1$X#m")).isPresent();
        assertThat(OverlaySymbolName.parse("a..C")).isEmpty();
        assertThat(OverlaySymbolName.parse(".a")).isEmpty();
        assertThat(OverlaySymbolName.parse("a.")).isEmpty();
        assertThat(OverlaySymbolName.parse("a-b.C")).isEmpty();
        assertThat(OverlaySymbolName.parse("#m")).isEmpty();
        assertThat(OverlaySymbolName.parse("a.Ⅻ")).as("a letter number").isPresent();
    }

    // --- OVL1-5: a failed reload of global-index.yaml keeps the stamp from before its read

    @Test
    void aGlobalIndexCompletedDuringAFailedReadIsReloadedAtTheNextCheck() throws IOException {
        Path root = Files.createDirectories(temp.resolve("checkout"));
        Path index = root.resolve(OverlayLoader.GLOBAL_INDEX);
        Files.writeString(index, "modules:\n  - name: a\n    scopePath: a/\n");
        InMemoryGit git = InMemoryGit.of(
                RepoSpec.builder().commit("c", List.of(), Map.of("a/x", "1\n")).build());
        SafeFiles files = new SafeFiles(root, 1 << 20);
        Snapshot good = new OverlayLoader(files, OverlayLimits.defaults(), git).load(Optional.empty(), Instant.EPOCH);
        assertThat(good.modules()).hasSize(1);

        write(index, "modules: [unclosed", 20_000);
        OverlayLoader racing = new OverlayLoader(files, OverlayLimits.defaults(), git, () -> {
            // The writer finishes the file between the read and the stamp
            write(index, "modules:\n  - name: b\n    scopePath: b/\n", 40_000);
        });
        Snapshot failed = racing.load(Optional.of(good), Instant.EPOCH);

        assertThat(failed.reloadError()).isPresent();
        assertThat(failed.modules()).extracting(m -> m.decl().name()).containsExactly("a");
        assertThat(racing.stamps(failed)).as("a change still to load").isNotEqualTo(failed.stamps());
    }

    private static void write(Path file, String content, long laterMillis) {
        try {
            Files.writeString(file, content);
            Files.setLastModifiedTime(
                    file, FileTime.fromMillis(Files.getLastModifiedTime(file).toMillis() + laterMillis));
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    // --- SafeFiles: the bound while reading

    @Test
    void aStreamLongerThanTheLimitIsRefusedWhileReading() throws IOException {
        assertThat(SafeFiles.readBounded(new ByteArrayInputStream(bytes("12345")), 5))
                .hasValueSatisfying(b -> assertThat(b).hasSize(5));
        assertThat(SafeFiles.readBounded(new ByteArrayInputStream(bytes("123456")), 5))
                .isEmpty();
    }
}
