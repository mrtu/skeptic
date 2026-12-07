package dev.joao.skeptic.mcp.read;

import static org.junit.jupiter.api.Assertions.*;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.mcp.internal.read.handlers.SourceHandler;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Tests for {@link SourceHandler}. */
class SourceHandlerTest {
    private final ObjectMapper mapper = new ObjectMapper();

    private InMemoryGit setupGit() {
        return InMemoryGit.of(new RepoSpec(
                List.of(
                        new RepoSpec.CommitSpec(
                                "base",
                                List.of(),
                                Map.of("src/Foo.java", "public class Foo {\n  int x = 1;\n}\n"),
                                Map.of()),
                        new RepoSpec.CommitSpec(
                                "head",
                                List.of("base"),
                                Map.of("src/Foo.java", "public class Foo {\n  int x = 2;\n  int y = 3;\n}\n"),
                                Map.of())),
                Map.of()));
    }

    private ReviewScope scope(InMemoryGit git) {
        return new ReviewScope(
                JobId.of("01JDTEST00000000000000000A"), PrNumber.of(100), git.sha("base"), git.sha("head"), Set.of());
    }

    @Test
    void returnsFileLines() {
        InMemoryGit git = setupGit();
        SourceHandler handler = new SourceHandler(git, mapper);

        JsonNode args = mapper.createObjectNode().put("path", "src/Foo.java").put("side", "HEAD");

        ToolResult result = handler.execute(scope(git), args);

        assertTrue(result.isSuccess());
        JsonNode data = result.data().get();
        assertEquals("src/Foo.java", data.get("path").asString());
        assertEquals("HEAD", data.get("side").asString());
        assertEquals(git.sha("head").hex(), data.get("commit").asString());

        JsonNode lines = data.get("lines");
        assertEquals(4, lines.size()); // the final newline ends line 4, it does not start a line 5
        assertEquals(1, lines.get(0).get("n").asInt());
        assertEquals("public class Foo {", lines.get(0).get("text").asString());
        assertEquals(2, lines.get(1).get("n").asInt());
        assertEquals("  int x = 2;", lines.get(1).get("text").asString());
    }

    @Test
    void returnsFileAtBaseCommit() {
        InMemoryGit git = setupGit();
        SourceHandler handler = new SourceHandler(git, mapper);

        JsonNode args = mapper.createObjectNode().put("path", "src/Foo.java").put("side", "BASE");

        ToolResult result = handler.execute(scope(git), args);

        assertTrue(result.isSuccess());
        JsonNode data = result.data().get();
        assertEquals(git.sha("base").hex(), data.get("commit").asString());
        JsonNode lines = data.get("lines");
        assertEquals(2, lines.get(1).get("n").asInt());
        assertEquals("  int x = 1;", lines.get(1).get("text").asString());
    }

    @Test
    void appliesLineRange() {
        InMemoryGit git = setupGit();
        SourceHandler handler = new SourceHandler(git, mapper);

        JsonNode args = mapper.createObjectNode()
                .put("path", "src/Foo.java")
                .put("side", "HEAD")
                .put("from", 2)
                .put("to", 2);

        ToolResult result = handler.execute(scope(git), args);

        assertTrue(result.isSuccess());
        JsonNode lines = result.data().get().get("lines");
        assertEquals(1, lines.size());
        assertEquals(2, lines.get(0).get("n").asInt());
        assertEquals("  int x = 2;", lines.get(0).get("text").asString());
    }

    @Test
    void returnsErrorForNonexistentFile() {
        InMemoryGit git = setupGit();
        SourceHandler handler = new SourceHandler(git, mapper);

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
        SourceHandler handler = new SourceHandler(git, mapper);

        JsonNode args = mapper.createObjectNode().put("path", "../etc/passwd").put("side", "HEAD");

        ToolResult result = handler.execute(scope(git), args);

        assertFalse(result.isSuccess());
        assertEquals("invalid_path", result.error().get().code());
    }

    @Test
    void refusesAbsolutePath() {
        InMemoryGit git = setupGit();
        SourceHandler handler = new SourceHandler(git, mapper);

        JsonNode args = mapper.createObjectNode().put("path", "/etc/passwd").put("side", "HEAD");

        ToolResult result = handler.execute(scope(git), args);

        assertFalse(result.isSuccess());
        assertEquals("invalid_path", result.error().get().code());
    }
}
