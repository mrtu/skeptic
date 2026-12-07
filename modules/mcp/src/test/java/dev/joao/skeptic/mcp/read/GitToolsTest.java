package dev.joao.skeptic.mcp.read;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.git.BlameLine;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.GrepFailedException;
import dev.joao.skeptic.core.git.GrepMatch;
import dev.joao.skeptic.core.git.LogEntry;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.RepoSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code source}, {@code grep} and {@code history} against git: blob size checked before reading (wave 2a review,
 * MCP-1 M1), grep limit passed to git, and the M7 details of {@code source} and {@code grep}.
 */
class GitToolsTest {
    private static final long HUGE = 100L * 1024 * 1024;

    private final ObjectMapper mapper = new ObjectMapper();
    private final InMemoryGit inner = InMemoryGit.of(new RepoSpec(
            List.of(new RepoSpec.CommitSpec(
                    "head",
                    List.of(),
                    Map.of(
                            "src/A.java", "one\ntwo\nthree\n",
                            "src/NoNewline.txt", "one\ntwo",
                            "src/Empty.txt", "",
                            "gen/Big.bin", "small in the fake, huge by its reported size"),
                    Map.of())),
            Map.of()));
    private final SizedGit git = new SizedGit(inner);
    private final ToolRegistry registry =
            ReadTools.createRegistry(new InMemoryPrSnapshots(), new InMemoryFactsStore(), git, mapper);
    private final ReviewScope scope = new ReviewScope(
            JobId.of("01JDTEST00000000000000000A"), PrNumber.of(3), inner.sha("head"), inner.sha("head"), Set.of());

    private ToolResult call(String tool, JsonNode args) {
        return registry.call(scope, tool, args);
    }

    private ObjectNode source(String path) {
        return mapper.createObjectNode().put("path", path).put("side", "HEAD");
    }

    // --- M1

    @Test
    void sourceRefusesABlobOverTheLimitWithoutReadingIt() {
        ToolResult result = call("source", source("gen/Big.bin"));

        assertThat(result.error()).hasValueSatisfying(e -> {
            assertThat(e.code()).isEqualTo("too_large");
            assertThat(e.message()).contains(Long.toString(HUGE));
        });
        assertThat(git.blobReads).isEmpty();
    }

    @Test
    void historyOmitsBlameForABlobOverTheLimitWithoutReadingIt() {
        JsonNode out = call("history", source("gen/Big.bin")).data().orElseThrow();

        assertThat(out.has("blame")).isFalse();
        assertThat(git.blobReads).isEmpty();
    }

    @Test
    void historyReadsASmallBlobOnce() {
        JsonNode out = call("history", source("src/A.java")).data().orElseThrow();

        assertThat(out.path("blame").path("authors")).isNotNull();
        assertThat(git.blobReads).containsExactly("src/A.java");
    }

    @Test
    void sourceStillReportsAMissingFile() {
        assertThat(call("source", source("src/Nope.java")).error())
                .hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("not_found"));
    }

    @Test
    void grepAsksGitForOneMatchOverTheLimitAndNoMore() {
        call("grep", mapper.createObjectNode().put("pattern", "o"));

        assertThat(git.grepLimits).containsExactly(201);
    }

    // --- M7: source lines and range

    @Test
    void aFinalNewlineDoesNotAddAPhantomLine() {
        JsonNode lines =
                call("source", source("src/A.java")).data().orElseThrow().path("lines");

        assertThat(lines).hasSize(3);
        assertThat(lines.get(2).path("n").asInt()).isEqualTo(3);
        assertThat(lines.get(2).path("text").asString()).isEqualTo("three");
    }

    @Test
    void aFileWithoutAFinalNewlineKeepsItsLastLine() {
        JsonNode lines =
                call("source", source("src/NoNewline.txt")).data().orElseThrow().path("lines");

        assertThat(lines).hasSize(2);
        assertThat(lines.get(1).path("text").asString()).isEqualTo("two");
    }

    @Test
    void anEmptyFileHasNoLines() {
        assertThat(call("source", source("src/Empty.txt")).data().orElseThrow().path("lines"))
                .isEmpty();
    }

    @Test
    void fromPastTheEndIsRefused() {
        ToolResult result = call("source", source("src/A.java").put("from", 4));

        assertThat(result.error()).hasValueSatisfying(e -> {
            assertThat(e.code()).isEqualTo("invalid_range");
            assertThat(e.message()).contains("from=4").contains("which has 3 lines");
        });
    }

    @Test
    void fromOnTheLastLineAndToPastTheEndGivesTheLastLine() {
        JsonNode lines = call("source", source("src/A.java").put("from", 3).put("to", 50))
                .data()
                .orElseThrow()
                .path("lines");

        assertThat(lines).hasSize(1);
        assertThat(lines.get(0).path("n").asInt()).isEqualTo(3);
    }

    // --- M7, F3-1: git is the judge of a pattern

    @Test
    void aPatternGitRefusesIsInvalidPatternWithGitsReasonNotAnEmptyResult() {
        git.failure = Optional.of(new GrepFailedException(
                GrepFailedException.Reason.INVALID_PATTERN, "repetition-operator operand invalid", "log text"));

        ToolResult result = call("grep", mapper.createObjectNode().put("pattern", "*foo"));

        assertThat(result.error()).hasValueSatisfying(e -> {
            assertThat(e.code()).isEqualTo("invalid_pattern");
            assertThat(e.message())
                    .contains("repetition-operator operand invalid")
                    .doesNotContain("log text");
        });
        assertThat(git.grepLimits).containsExactly(201);
    }

    @Test
    void aGlobGitRefusesIsInvalidGlob() {
        git.failure = Optional.of(
                new GrepFailedException(GrepFailedException.Reason.INVALID_GLOB, "invalid pathspec magic", "log text"));

        ToolResult result =
                call("grep", mapper.createObjectNode().put("pattern", "x").put("pathGlob", ":(bad)x"));

        assertThat(result.error()).hasValueSatisfying(e -> {
            assertThat(e.code()).isEqualTo("invalid_glob");
            assertThat(e.message()).contains("invalid pathspec magic");
        });
    }

    @Test
    void aSearchThatCouldNotRunIsUnavailableAndSaysItIsNotAnEmptyResult() {
        git.failure = Optional.of(
                new GrepFailedException(GrepFailedException.Reason.FAILED, "", "git grep exited 128: /secret/repo"));

        ToolResult result = call("grep", mapper.createObjectNode().put("pattern", "x"));

        assertThat(result.error()).hasValueSatisfying(e -> {
            assertThat(e.code()).isEqualTo("unavailable");
            assertThat(e.message()).contains("not an empty result").doesNotContain("secret");
        });
    }

    @Test
    void aSearchPastItsTimeoutIsUnavailable() {
        git.failure = Optional.of(new InfrastructureException("git grep timed out after PT30S in /secret/repo"));

        ToolResult result = call("grep", mapper.createObjectNode().put("pattern", "x"));

        assertThat(result.error()).hasValueSatisfying(e -> {
            assertThat(e.code()).isEqualTo("unavailable");
            assertThat(e.message()).contains("not an empty result").doesNotContain("secret");
        });
    }

    @ParameterizedTest
    @ValueSource(strings = {"*foo", "foo\\", "(", "[a", "+x"})
    void theFakesOwnRegexErrorsAreInvalidPatternToo(String pattern) {
        // InMemoryGit types its regex errors as git does, so tests over the fake see the same contract
        ToolResult result = call("grep", mapper.createObjectNode().put("pattern", pattern));

        assertThat(result.error()).hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("invalid_pattern"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"foo(", "x{3,1}", "t(w|h)o", "[[:alpha:]]+", "a\\)"})
    void everyPatternGoesToGitAsGiven(String pattern) {
        call("grep", mapper.createObjectNode().put("pattern", pattern));

        assertThat(git.grepPatterns).containsExactly(pattern);
    }

    /** InMemoryGit that reports {@link #HUGE} bytes for {@code gen/Big.bin} and records reads. */
    private static final class SizedGit implements GitObjects {
        final InMemoryGit delegate;
        final List<String> blobReads = new ArrayList<>();
        final List<Integer> grepLimits = new ArrayList<>();
        final List<String> grepPatterns = new ArrayList<>();
        Optional<RuntimeException> failure = Optional.empty();

        SizedGit(InMemoryGit delegate) {
            this.delegate = delegate;
        }

        @Override
        public java.util.OptionalLong blobSize(CommitSha commit, RepoPath path) {
            if (path.value().equals("gen/Big.bin")) {
                return java.util.OptionalLong.of(HUGE);
            }
            return delegate.blobSize(commit, path);
        }

        @Override
        public Optional<byte[]> blob(CommitSha commit, RepoPath path) {
            blobReads.add(path.value());
            return delegate.blob(commit, path);
        }

        @Override
        public Optional<CommitSha> resolve(String ref) {
            return delegate.resolve(ref);
        }

        @Override
        public Optional<CommitSha> mergeBase(CommitSha a, CommitSha b) {
            return delegate.mergeBase(a, b);
        }

        @Override
        public List<RepoPath> files(CommitSha commit, String glob) {
            return delegate.files(commit, glob);
        }

        @Override
        public boolean isAncestor(CommitSha ancestor, CommitSha descendant) {
            return delegate.isAncestor(ancestor, descendant);
        }

        @Override
        public List<GrepMatch> grep(CommitSha commit, String pattern, String pathGlob, int limit) {
            grepLimits.add(limit);
            grepPatterns.add(pattern);
            if (failure.isPresent()) {
                throw failure.get();
            }
            return delegate.grep(commit, pattern, pathGlob, limit);
        }

        @Override
        public List<LogEntry> log(CommitSha commit, RepoPath path, int limit) {
            return delegate.log(commit, path, limit);
        }

        @Override
        public List<BlameLine> blame(CommitSha commit, RepoPath path, LineRange lines) {
            return delegate.blame(commit, path, lines);
        }
    }
}
