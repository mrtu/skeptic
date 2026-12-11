package dev.joao.skeptic.overlay.internal.read;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.overlay.read.OverlayEvidence;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Parser, names and files: cases from the wave UXa review of the overlay reader. */
class OverlayReadEdgeTest {
    private final OverlayParser parser = new OverlayParser(100, 50);
    private final List<String> problems = new ArrayList<>();

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    private static Optional<OverlayEvidence> evidence(String text) {
        return OverlayParser.evidence(text, "");
    }

    private static OverlayEvidence at(String file, int line) {
        return new OverlayEvidence(RepoPath.of(file), line);
    }

    // --- OVL1-1: evidence in linear time

    @Test
    void evidenceInAHugeStringIsFoundInLinearTime() {
        String noColon = "a".repeat(400_000);
        String manyDots = "a.b".repeat(150_000) + ":12";
        String manyColons = "x.java:".repeat(60_000);

        assertThat(assertTimeoutPreemptively(Duration.ofSeconds(5), () -> evidence(noColon)))
                .isEmpty();
        assertThat(assertTimeoutPreemptively(Duration.ofSeconds(5), () -> evidence(manyDots)))
                .contains(at(manyDots.substring(0, manyDots.length() - 3), 12));
        assertThat(assertTimeoutPreemptively(Duration.ofSeconds(5), () -> evidence(manyColons)))
                .isEmpty();
    }

    @Test
    void evidenceKeepsTheRulesOfTheExpressionItReplaced() {
        assertThat(evidence("[a/B.java:7]")).contains(at("a/B.java", 7));
        assertThat(evidence("at\ta/B.java:7")).contains(at("a/B.java", 7));
        assertThat(evidence("a/B.java:1234567890")).as("at most nine digits").contains(at("a/B.java", 123456789));
        assertThat(evidence("a/B.ja-va:3"))
                .as("an extension is letters and digits")
                .isEmpty();
        assertThat(evidence("a/B.:3")).isEmpty();
        assertThat(evidence(".java:3")).isEmpty();
        assertThat(evidence("x.y:3")).contains(at("x.y", 3));
        assertThat(evidence("a.b/c.java:4")).contains(at("a.b/c.java", 4));
        assertThat(evidence("a/B.java: 3")).isEmpty();
        assertThat(evidence("a/B.java:x then c/D.md:8")).contains(at("c/D.md", 8));
        assertThat(evidence("a/B.java:")).isEmpty();
        assertThat(evidence("a/B.java:0")).isEmpty();
        assertThat(evidence("")).isEmpty();
        assertThat(evidence("rewrites parent,DashboardService.java:207"))
                .as("a comma ends a path, as the CLI's own example writes it")
                .contains(at("DashboardService.java", 207));
        assertThat(evidence("see ../x/A.java:3"))
                .as("not a path in the repository")
                .isEmpty();
    }

    @Test
    void evidenceInANoteResolvesAgainstTheScope() {
        assertThat(OverlayParser.evidence("does X, graphql/Foo.java:12", "polymon/handlers/"))
                .contains(at("polymon/handlers/graphql/Foo.java", 12));
        assertThat(OverlayParser.evidence("now in polymon/handlers/u2m/Bar.java:339", "polymon/handlers/"))
                .as("already from the repository root")
                .contains(at("polymon/handlers/u2m/Bar.java", 339));
        assertThat(OverlayParser.evidence("see /common/Baz.java:3", "polymon/handlers/"))
                .contains(at("common/Baz.java", 3));
    }

    @Test
    void findingEvidenceIsCutBeforeItIsParsed() {
        String json = """
                {"findings": [{"id": "F", "summary": "s",
                  "evidence": ["%sa/B.java:3", "%sc/D.java:4"]}]}
                """.formatted("x".repeat(2_000), "y".repeat(900));

        assertThat(parser.findings(bytes(json), "", problems::add).getFirst().evidence())
                .containsExactly(at("y".repeat(900) + "c/D.java", 4));
        assertThat(problems).containsExactly("1 evidence items that are not file:line are ignored: F");
    }

    // --- OVL1-9: YAML aliases

    @Test
    void yamlAliasesFailTheFile() {
        assertThatThrownBy(() -> parser.globalIndexQuestions(
                        bytes("x: &a polymon/\nentryPoints:\n  q:\n    - *a\n"), problems::add))
                .isInstanceOf(OverlayParser.MalformedFileException.class)
                .hasMessage("aliases are not supported");
        assertThatThrownBy(() -> parser.globalIndexQuestions(
                        bytes("defaults: &d {q: [a]}\nentryPoints:\n  <<: *d\n"), problems::add))
                .isInstanceOf(OverlayParser.MalformedFileException.class);
        assertThatThrownBy(() -> parser.globalIndexQuestions(bytes("entryPoints: [\n"), problems::add))
                .isInstanceOf(OverlayParser.MalformedFileException.class)
                .hasMessageStartingWith("not valid YAML (line ");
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

    // --- SafeFiles: the bound while reading

    @Test
    void aStreamLongerThanTheLimitIsRefusedWhileReading() throws IOException {
        assertThat(SafeFiles.readBounded(new ByteArrayInputStream(bytes("12345")), 5))
                .hasValueSatisfying(b -> assertThat(b).hasSize(5));
        assertThat(SafeFiles.readBounded(new ByteArrayInputStream(bytes("123456")), 5))
                .isEmpty();
    }
}
