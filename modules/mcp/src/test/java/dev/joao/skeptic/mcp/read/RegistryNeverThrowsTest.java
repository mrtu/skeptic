package dev.joao.skeptic.mcp.read;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.git.BlameLine;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.GrepMatch;
import dev.joao.skeptic.core.git.LogEntry;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.mcp.internal.read.ToolRegistryImpl;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

/** {@link ToolRegistry#call} never throws, and says nothing of the exception (wave 2a review, MCP-1 M2). */
class RegistryNeverThrowsTest {
    private static final String SECRET = "/Users/someone/clone/.git: secret detail";
    private static final CommitSha SHA = CommitSha.of("1".repeat(40));

    private final ObjectMapper mapper = new ObjectMapper();
    private final ReviewScope scope =
            new ReviewScope(JobId.of("01JDTEST00000000000000000A"), PrNumber.of(1), SHA, SHA, Set.of());

    private ToolRegistry registryWith(ToolHandler handler) {
        ToolRegistry registry = new ToolRegistryImpl();
        registry.register(
                "boom", mapper.readTree("{\"type\":\"object\"}"), mapper.readTree("{\"type\":\"object\"}"), handler);
        return registry;
    }

    @Test
    void aRuntimeExceptionBecomesAnInternalErrorWithoutItsText() {
        ToolResult result = registryWith((s, a) -> {
                    throw new IllegalStateException(SECRET);
                })
                .call(scope, "boom", mapper.createObjectNode());

        assertThat(result.error()).hasValueSatisfying(e -> {
            assertThat(e.code()).isEqualTo("internal_error");
            assertThat(e.message()).doesNotContain("secret").doesNotContain("IllegalState");
            assertThat(e.details()).isEmpty();
        });
    }

    @Test
    void aStackOverflowBecomesAnInternalError() {
        ToolResult result = registryWith((s, a) -> {
                    throw new StackOverflowError(SECRET);
                })
                .call(scope, "boom", mapper.createObjectNode());

        assertThat(result.error()).hasValueSatisfying(e -> assertThat(e.code()).isEqualTo("internal_error"));
    }

    @Test
    void aGitPortThatThrowsOnAPrFileNameDoesNotEscapeGrep() {
        // RealGitObjects.grep throws NumberFormatException for a match in a file named a:b.txt (GIT-1 parsing)
        GitObjects git = new ThrowingGit(new NumberFormatException("For input string: \"b.txt\""));
        ToolRegistry registry =
                ReadTools.createRegistry(new InMemoryPrSnapshots(), new InMemoryFactsStore(), git, mapper);

        ToolResult result =
                registry.call(scope, "grep", mapper.createObjectNode().put("pattern", "x"));

        assertThat(result.error()).hasValueSatisfying(e -> {
            assertThat(e.code()).isEqualTo("internal_error");
            assertThat(e.message()).doesNotContain("b.txt");
        });
    }

    @Test
    void aGitPortThatThrowsDoesNotEscapeSourceOrHistory() {
        GitObjects git = new ThrowingGit(new IllegalArgumentException("backslash in path " + SECRET));
        ToolRegistry registry =
                ReadTools.createRegistry(new InMemoryPrSnapshots(), new InMemoryFactsStore(), git, mapper);

        for (String tool : List.of("source", "history")) {
            ToolResult result = registry.call(
                    scope, tool, mapper.createObjectNode().put("path", "a.txt").put("side", "HEAD"));
            assertThat(result.error()).as(tool).hasValueSatisfying(e -> {
                assertThat(e.code()).isEqualTo("internal_error");
                assertThat(e.message()).doesNotContain("secret");
            });
        }
    }

    /** Every method throws the given exception. */
    private record ThrowingGit(RuntimeException failure) implements GitObjects {
        @Override
        public Optional<byte[]> blob(CommitSha commit, RepoPath path) {
            throw failure;
        }

        @Override
        public Optional<CommitSha> resolve(String ref) {
            throw failure;
        }

        @Override
        public Optional<CommitSha> mergeBase(CommitSha a, CommitSha b) {
            throw failure;
        }

        @Override
        public List<RepoPath> files(CommitSha commit, String glob) {
            throw failure;
        }

        @Override
        public boolean isAncestor(CommitSha ancestor, CommitSha descendant) {
            throw failure;
        }

        @Override
        public List<GrepMatch> grep(CommitSha commit, String pattern, String pathGlob, int limit) {
            throw failure;
        }

        @Override
        public List<LogEntry> log(CommitSha commit, RepoPath path, int limit) {
            throw failure;
        }

        @Override
        public List<BlameLine> blame(CommitSha commit, RepoPath path, LineRange lines) {
            throw failure;
        }
    }
}
