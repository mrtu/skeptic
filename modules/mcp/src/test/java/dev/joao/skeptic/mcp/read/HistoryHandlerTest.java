package dev.joao.skeptic.mcp.read;

import static org.junit.jupiter.api.Assertions.*;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.mcp.internal.read.handlers.HistoryHandler;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Tests for {@link HistoryHandler}. */
class HistoryHandlerTest {
    private final ObjectMapper mapper = new ObjectMapper();

    private InMemoryGit setupGit() {
        return InMemoryGit.of(new RepoSpec(
                List.of(
                        new RepoSpec.CommitSpec(
                                "initial", List.of(), Map.of("src/Foo.java", "public class Foo {}\n"), Map.of()),
                        new RepoSpec.CommitSpec(
                                "feature",
                                List.of("initial"),
                                Map.of("src/Foo.java", "public class Foo {\n  int x;\n}\n"),
                                Map.of()),
                        new RepoSpec.CommitSpec(
                                "head",
                                List.of("feature"),
                                Map.of("src/Foo.java", "public class Foo {\n  int x;\n  int y;\n}\n"),
                                Map.of())),
                Map.of()));
    }

    private ReviewScope scope(InMemoryGit git) {
        return new ReviewScope(
                JobId.of("01JDTEST00000000000000000A"),
                PrNumber.of(100),
                git.sha("initial"),
                git.sha("head"),
                Set.of());
    }

    @Test
    void returnsLogAndBlame() {
        InMemoryGit git = setupGit();
        HistoryHandler handler = new HistoryHandler(git, mapper);

        JsonNode args = mapper.createObjectNode().put("path", "src/Foo.java").put("side", "HEAD");

        ToolResult result = handler.execute(scope(git), args);

        assertTrue(result.isSuccess());
        JsonNode data = result.data().get();
        assertEquals("src/Foo.java", data.get("path").asString());
        assertEquals("HEAD", data.get("side").asString());
        assertEquals(git.sha("head").hex(), data.get("commit").asString());

        // Log should contain commits
        JsonNode commits = data.get("commits");
        assertNotNull(commits);
        assertTrue(commits.size() > 0);

        // Check log entry structure
        JsonNode firstCommit = commits.get(0);
        assertTrue(firstCommit.has("sha"));
        assertTrue(firstCommit.has("date"));
        assertTrue(firstCommit.has("author"));
        assertTrue(firstCommit.has("subject"));

        // Blame should be present
        JsonNode blame = data.get("blame");
        assertNotNull(blame);
        assertTrue(blame.has("authors"));
    }

    @Test
    void returnsHistoryAtBaseCommit() {
        InMemoryGit git = setupGit();
        HistoryHandler handler = new HistoryHandler(git, mapper);

        JsonNode args = mapper.createObjectNode().put("path", "src/Foo.java").put("side", "BASE");

        ToolResult result = handler.execute(scope(git), args);

        assertTrue(result.isSuccess());
        JsonNode data = result.data().get();
        assertEquals(git.sha("initial").hex(), data.get("commit").asString());
    }

    @Test
    void returnsErrorForNonexistentFile() {
        InMemoryGit git = setupGit();
        HistoryHandler handler = new HistoryHandler(git, mapper);

        JsonNode args =
                mapper.createObjectNode().put("path", "src/Missing.java").put("side", "HEAD");

        ToolResult result = handler.execute(scope(git), args);

        assertFalse(result.isSuccess());
        assertEquals("not_found", result.error().get().code());
        assertTrue(result.error().get().message().contains("File not found"));
    }

    @Test
    void refusesPathTraversal() {
        InMemoryGit git = setupGit();
        HistoryHandler handler = new HistoryHandler(git, mapper);

        JsonNode args = mapper.createObjectNode().put("path", "../etc/passwd").put("side", "HEAD");

        ToolResult result = handler.execute(scope(git), args);

        assertFalse(result.isSuccess());
        assertEquals("invalid_path", result.error().get().code());
    }

    @Test
    void refusesAbsolutePath() {
        InMemoryGit git = setupGit();
        HistoryHandler handler = new HistoryHandler(git, mapper);

        JsonNode args = mapper.createObjectNode().put("path", "/etc/passwd").put("side", "HEAD");

        ToolResult result = handler.execute(scope(git), args);

        assertFalse(result.isSuccess());
        assertEquals("invalid_path", result.error().get().code());
    }

    @Test
    void returnsInvalidSideError() {
        InMemoryGit git = setupGit();
        HistoryHandler handler = new HistoryHandler(git, mapper);

        JsonNode args = mapper.createObjectNode().put("path", "src/Foo.java").put("side", "MIDDLE");

        ToolResult result = handler.execute(scope(git), args);

        assertFalse(result.isSuccess());
        assertEquals("invalid_side", result.error().get().code());
    }
}
