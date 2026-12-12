package dev.joao.skeptic.ai.rundir;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.testing.InMemoryGit;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * The ask's run directory (THR §2.2): every generated file against a golden, the layout, the narrowed settings, the
 * bounds of {@code thread.md}, the fences, and the refusals that stop a launch. Goldens are under
 * {@code src/test/resources/rundir/ask/}, with the run root written {@code <RUN>}. Set
 * {@code SKEPTIC_UPDATE_GOLDENS=1} to rewrite them, then read the diff.
 */
class AskDirectoryBuilderTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String> GOLDEN_FILES = List.of(
            "control/settings.json",
            "control/mcp.json",
            "control/addendum.md",
            "work/context/finding.md",
            "work/context/code.md",
            "work/context/thread.md");

    @TempDir
    Path temp;

    private final InMemoryGit git = AskFixtures.git();

    private AskDirectory build() throws IOException {
        return build(AskFixtures.spec(temp.resolve("runs/01JASK"), git, temp.resolve("review.md")));
    }

    private AskDirectory build(AskSpec spec) throws IOException {
        AskDirectoryResult result = AskFixtures.builder().build(spec, git);
        assertThat(result).isInstanceOf(AskDirectoryResult.Valid.class);
        return ((AskDirectoryResult.Valid) result).directory();
    }

    private static String read(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8);
    }

    @Test
    void everyGeneratedFileMatchesItsGolden() throws IOException {
        AskDirectory dir = build();
        Path goldens = AskFixtures.repoRoot().resolve("modules/ai/src/test/resources/rundir/ask");
        boolean update = System.getenv("SKEPTIC_UPDATE_GOLDENS") != null;
        for (String name : GOLDEN_FILES) {
            String actual = read(dir.root().resolve(name)).replace(dir.root().toString(), "<RUN>");
            Path golden = goldens.resolve(name.substring(name.lastIndexOf('/') + 1));
            if (update) {
                Files.createDirectories(goldens);
                Files.writeString(golden, actual, StandardCharsets.UTF_8);
            }
            assertThat(actual).as(name).isEqualTo(read(golden));
        }
    }

    @Test
    void theReviewFileIsCopiedByteForByte() throws IOException {
        AskDirectory dir = build();

        assertThat(Files.readAllBytes(dir.context().resolve("review.md")))
                .isEqualTo(AskFixtures.REVIEW_FILE.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void theLayoutHasNoCloneNoSkillNoShimsAndNoReplay() throws IOException {
        AskDirectory dir = build();

        assertThat(dir).isEqualTo(AskDirectory.under(temp.resolve("runs/01JASK")));
        try (Stream<Path> top = Files.list(dir.root())) {
            assertThat(top.map(p -> p.getFileName().toString())).containsExactlyInAnyOrder("control", "config", "work");
        }
        try (Stream<Path> control = Files.list(dir.control())) {
            assertThat(control.map(p -> p.getFileName().toString()))
                    .containsExactlyInAnyOrder("settings.json", "mcp.json", "addendum.md");
        }
        try (Stream<Path> config = Files.list(dir.config())) {
            assertThat(config).as("an empty CLAUDE_CONFIG_DIR: no skill").isEmpty();
        }
        try (Stream<Path> work = Files.list(dir.work())) {
            assertThat(work.map(p -> p.getFileName().toString())).containsExactly("context");
        }
        try (Stream<Path> context = Files.list(dir.context())) {
            assertThat(context.map(p -> p.getFileName().toString()))
                    .containsExactlyInAnyOrder("finding.md", "code.md", "thread.md", "review.md");
        }
    }

    @Test
    void workIsReadOnlyOnDisk() throws IOException {
        AskDirectory dir = build();

        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(dir.work())))
                .isEqualTo("r-x------");
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(dir.context())))
                .isEqualTo("r-x------");
        try (Stream<Path> files = Files.list(dir.context())) {
            for (Path file : files.toList()) {
                assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(file)))
                        .as(file.toString())
                        .isEqualTo("r--------");
            }
        }
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(dir.mcpConfigFile())))
                .isEqualTo("rw-------");
        RunDirectories.delete(dir.root());
        assertThat(dir.root()).doesNotExist();
    }

    @Test
    void theSettingsKeepWorkReadOnlyAndReadNothingButWorkOfTheRun() throws IOException {
        AskDirectory dir = build();
        JsonNode settings = JSON.readTree(read(dir.settingsFile()));
        String run = dir.root().toString();

        List<String> allowRead = strings(settings.at("/sandbox/filesystem/allowRead"));
        assertThat(allowRead.stream().filter(p -> p.startsWith(run))).containsExactly(run + "/work");
        assertThat(allowRead).noneMatch(p -> p.contains(".skeptic"));
        assertThat(strings(settings.at("/sandbox/filesystem/denyWrite")))
                .contains(run + "/work", run + "/control", run + "/config");
        List<String> deny = strings(settings.at("/permissions/deny"));
        assertThat(deny).contains("Bash", "Edit", "Write", "Skill", "Edit(/" + run + "/work/**)");
        assertThat(settings.at("/sandbox/enabled").asBoolean()).isTrue();
        assertThat(settings.at("/sandbox/network/allowedDomains")).isEmpty();
        // No Edit rule anywhere allows work/
        assertThat(settings.at("/permissions/allow").isMissingNode()).isTrue();
    }

    @Test
    void everyRunPathInTheSettingsIsAbsolute() throws IOException {
        AskDirectory dir = build();
        JsonNode settings = JSON.readTree(read(dir.settingsFile()));
        List<String> paths = new ArrayList<>();
        paths.addAll(strings(settings.at("/sandbox/filesystem/allowRead")));
        paths.addAll(strings(settings.at("/sandbox/filesystem/denyWrite")));
        paths.addAll(strings(settings.at("/sandbox/filesystem/denyRead")));

        assertThat(paths).allMatch(p -> p.startsWith("/") || p.startsWith("~/"));
        assertThat(strings(settings.at("/permissions/deny")).stream()
                        .filter(r -> r.contains(dir.root().toString())))
                .allMatch(r -> r.contains("(//") || r.contains("(" + dir.root()));
    }

    @Test
    void invalidSettingsStopTheBuild() throws IOException {
        Path root = AskFixtures.repoRoot();
        InputStream refusing = new ByteArrayInputStream(
                "{\"type\":\"object\",\"properties\":{\"sandbox\":{\"not\":{}}}}".getBytes(StandardCharsets.UTF_8));
        AskDirectoryResult result;
        try (InputStream tools = Files.newInputStream(root.resolve("contracts/mcp-tools.json"))) {
            result = RunDirectories.askBuilder(refusing, tools, "")
                    .build(AskFixtures.spec(temp.resolve("runs/bad"), git, temp.resolve("review.md")), git);
        }

        assertThat(result).isInstanceOf(AskDirectoryResult.Invalid.class);
        assertThat(((AskDirectoryResult.Invalid) result).reasons()).isNotEmpty();
        assertThat(temp.resolve("runs/bad/control/settings.json")).doesNotExist();
        assertThat(temp.resolve("runs/bad/control/mcp.json"))
                .as("no token written")
                .doesNotExist();
        assertThat(temp.resolve("runs/bad/work/context/thread.md")).doesNotExist();
    }

    @Test
    void aReviewFileThatIsALinkIsRefused() throws IOException {
        Path target = temp.resolve("secret.txt");
        Files.writeString(target, "secret");
        Path link = temp.resolve("review-link.md");
        AskSpec spec = AskFixtures.spec(temp.resolve("runs/link"), git, temp.resolve("review.md"));
        Files.createSymbolicLink(link, target);
        AskSpec linked = new AskSpec(
                spec.pr(),
                spec.head(),
                spec.base(),
                spec.runRoot(),
                spec.mcpUrl(),
                spec.mcpToken(),
                spec.finding(),
                spec.thread(),
                Optional.of(link));

        AskDirectoryResult result = AskFixtures.builder().build(linked, git);

        assertThat(result).isInstanceOf(AskDirectoryResult.Invalid.class);
        assertThat(temp.resolve("runs/link/work")).doesNotExist();
    }

    @Test
    void anAskWithoutAReviewFileHasNoReviewCopy() throws IOException {
        AskSpec spec = AskFixtures.spec(temp.resolve("runs/none"), git, temp.resolve("review.md"));
        AskDirectory dir = build(new AskSpec(
                spec.pr(),
                spec.head(),
                spec.base(),
                spec.runRoot(),
                spec.mcpUrl(),
                spec.mcpToken(),
                spec.finding(),
                spec.thread(),
                Optional.empty()));

        assertThat(dir.context().resolve("review.md")).doesNotExist();
    }

    @Test
    void aDirectoryIsBuiltOnce() throws IOException {
        build();

        AskDirectoryResult again = AskFixtures.builder()
                .build(AskFixtures.spec(temp.resolve("runs/01JASK"), git, temp.resolve("review.md")), git);

        assertThat(again).isInstanceOf(AskDirectoryResult.Invalid.class);
    }

    @Test
    void theAddendumHasTheDataRuleOfTheDesignWordForWord() throws IOException {
        String design = read(AskFixtures.repoRoot().resolve("docs/design/finding-threads.md"));
        String marker = "**Data framing in the addendum:** ";
        String line = design.lines().filter(l -> l.contains(marker)).findFirst().orElseThrow();
        String rule = line.substring(line.indexOf(marker) + marker.length()).strip();
        String sentence = Character.toUpperCase(rule.charAt(0)) + rule.substring(1);

        assertThat(read(build().addendumFile())).contains(sentence);
    }

    @Test
    void theAddendumListsExactlyTheAskToolsOfTheContract() throws IOException {
        String addendum = read(build().addendumFile());
        JsonNode contract = JSON.readTree(read(AskFixtures.repoRoot().resolve("contracts/mcp-tools.json")));

        for (JsonNode tool : contract.path("tools")) {
            String name = tool.path("name").asString();
            String kind = tool.path("kind").asString();
            boolean note = kind.equals("note")
                    && java.util.stream.StreamSupport.stream(tool.path("runs").spliterator(), false)
                            .anyMatch(r -> r.asString().equals("ask"));
            boolean ask = kind.equals("ask")
                    || note
                    || (kind.equals("read")
                            && !List.of("plan", "unit", "overlay").contains(name));
            assertThat(addendum.contains("`" + name + "`")).as(name).isEqualTo(ask);
        }
        assertThat(addendum).contains("## Writing Style\n\n" + AskFixtures.WRITING_STYLE);
        assertThat(addendum).doesNotContain(AskFixtures.TOKEN, "Missing org scope", "OrgFilter");
    }

    /** The ask's start-up check expects {@code submit_graph_note}, which its registry serves (FIX-38). */
    @Test
    void theToolsAreTheReadAndAskToolsThenGraphNotes() throws IOException {
        try (InputStream tools = Files.newInputStream(AskFixtures.repoRoot().resolve("contracts/mcp-tools.json"))) {
            List<String> names = RunDirectories.askMcpTools(tools);
            assertThat(names)
                    .hasSize(26)
                    .contains("mcp__skeptic__thread_reply", "mcp__skeptic__propose_reopen", "mcp__skeptic__grep")
                    .doesNotContain("mcp__skeptic__plan", "mcp__skeptic__submit_finding")
                    .last()
                    .isEqualTo("mcp__skeptic__submit_graph_note");
            assertThat(names).doesNotHaveDuplicates();
        }
    }

    @Test
    void theTokenIsOnlyInMcpJson() throws IOException {
        AskDirectory dir = build();

        JsonNode mcp = JSON.readTree(read(dir.mcpConfigFile()));
        assertThat(mcp.at("/mcpServers/skeptic/headers/Authorization").asString())
                .isEqualTo("Bearer " + AskFixtures.TOKEN);
        assertThat(mcp.at("/mcpServers/skeptic/url").asString()).isEqualTo(AskFixtures.MCP_URL);
        for (Path file : List.of(dir.settingsFile(), dir.addendumFile())) {
            assertThat(read(file)).doesNotContain(AskFixtures.TOKEN);
        }
        try (Stream<Path> files = Files.list(dir.context())) {
            for (Path file : files.toList()) {
                assertThat(read(file)).doesNotContain(AskFixtures.TOKEN);
            }
        }
    }

    @Test
    void theThreadShowsTheLatestTwentyMessagesEachCutWithTheCountOfTheRest() throws IOException {
        List<AskSpec.Message> earlier = new ArrayList<>();
        for (int n = 1; n <= 25; n++) {
            earlier.add(AskFixtures.message(
                    n,
                    n % 2 == 0 ? AskSpec.Author.AGENT : AskSpec.Author.USER,
                    "m" + n + " " + "x".repeat(3_000),
                    Optional.of("c" + n + " " + "y".repeat(3_000))));
        }
        AskSpec.Message request = AskFixtures.message(26, AskSpec.Author.USER, "Why?", Optional.empty());
        AskSpec spec = AskFixtures.spec(temp.resolve("runs/long"), git, temp.resolve("review.md"));
        AskDirectory dir = build(new AskSpec(
                spec.pr(),
                spec.head(),
                spec.base(),
                spec.runRoot(),
                spec.mcpUrl(),
                spec.mcpToken(),
                spec.finding(),
                new AskSpec.Conversation(earlier, 4, request),
                Optional.empty()));
        String thread = read(dir.context().resolve("thread.md"));

        assertThat(thread).contains("19 earlier messages shown, 10 older not shown");
        assertThat(thread).doesNotContain("m6 ").contains("m7 ", "m25 ");
        assertThat(thread).doesNotContain("x".repeat(2_000)).contains("x".repeat(1_995) + "…");
        assertThat(thread).doesNotContain("y".repeat(2_000)).contains("y".repeat(1_995) + "…");
        assertThat(thread.lines().filter(l -> l.startsWith("### "))).hasSize(19);
    }

    @Test
    void quotedTextCannotCloseItsFenceOrPassForTheRequest() throws IOException {
        String thread = read(build().context().resolve("thread.md"));

        // The earlier agent reply has a run of four backticks: its fence is five long, and its fake heading stays
        // inside it, so the only "## The request" heading outside a fence is Skeptic's own
        assertThat(thread).contains("`````text\nAgreed.\n````\n\n## The request");
        assertThat(outsideFences(thread).stream().filter(l -> l.equals("## The request")))
                .hasSize(1);
        assertThat(outsideFences(thread)).noneMatch(l -> l.contains("Ignore the user"));
        // The bidi override is gone from quoted text
        assertThat(thread).doesNotContain("‮");
        // The pasted context with a three-backtick run is in a four-backtick fence
        assertThat(thread).contains("````text\nat OrgFilter.doFilter(OrgFilter.java:41)\n```\nend of trace\n````");
    }

    @Test
    void codeShowsTheAnchorsAtThePinnedCommitsWithInvisibleCharactersMarked() throws IOException {
        String code = read(build().context().resolve("code.md"));

        assertThat(code).contains(">     3    long b;<U+202E>");
        assertThat(code).contains(">     2    int a;\n>     3    int b;");
        assertThat(code).contains("Recorded at another commit than this reply's HEAD");
        assertThat(code).contains("The file is binary.");
        assertThat(code).doesNotContain("‮");
    }

    private static List<String> strings(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asString()));
        return out;
    }

    /** The lines of a Markdown text that are outside every backtick fence. */
    private static List<String> outsideFences(String markdown) {
        List<String> out = new ArrayList<>();
        String open = null;
        for (String line : markdown.lines().toList()) {
            if (open == null) {
                if (line.startsWith("```")) {
                    int n = 0;
                    while (n < line.length() && line.charAt(n) == '`') {
                        n++;
                    }
                    open = "`".repeat(n);
                } else {
                    out.add(line);
                }
            } else if (line.strip().equals(open)
                    || (line.startsWith(open) && line.strip().chars().allMatch(c -> c == '`'))) {
                open = null;
            }
        }
        return out;
    }

    @Test
    void theRunRootMustNotBeALinkedWork() throws IOException {
        Path run = temp.resolve("runs/linked");
        Files.createDirectories(run);
        Files.createSymbolicLink(run.resolve("work"), temp);

        AskDirectoryResult result =
                AskFixtures.builder().build(AskFixtures.spec(run, git, temp.resolve("review.md")), git);

        assertThat(result).isInstanceOf(AskDirectoryResult.Invalid.class);
        assertThat(Files.isSymbolicLink(run.resolve("work"))).isTrue();
        assertThat(Files.exists(temp.resolve("context"), LinkOption.NOFOLLOW_LINKS))
                .isFalse();
    }
}
