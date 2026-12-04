package dev.joao.skeptic.mcp.read;

import static org.junit.jupiter.api.Assertions.*;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.mcp.internal.read.handlers.GrepHandler;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Tests for {@link GrepHandler}. */
class GrepHandlerTest {
    private final ObjectMapper mapper = new ObjectMapper();

    private InMemoryGit setupGit() {
        return InMemoryGit.of(new RepoSpec(
                List.of(
                        new RepoSpec.CommitSpec(
                                "base",
                                List.of(),
                                Map.of(
                                        "src/Foo.java", "public class Foo {\n  private int secret = 42;\n}\n",
                                        "src/Bar.java", "public class Bar {\n  public void bar() {}\n}\n",
                                        "test/FooTest.java", "public class FooTest {\n  private int secret = 99;\n}\n"),
                                Map.of()),
                        new RepoSpec.CommitSpec(
                                "head",
                                List.of("base"),
                                Map.of(
                                        "src/Foo.java",
                                                "public class Foo {\n  private int secret = 42;\n  private String password = \"admin\";\n}\n",
                                        "src/Bar.java", "public class Bar {\n  public void bar() {}\n}\n",
                                        "test/FooTest.java", "public class FooTest {\n  private int secret = 99;\n}\n"),
                                Map.of())),
                Map.of()));
    }

    private ReviewScope scope(InMemoryGit git) {
        return new ReviewScope(
                JobId.of("01JDTEST00000000000000000A"), PrNumber.of(100), git.sha("base"), git.sha("head"), Set.of());
    }

    @Test
    void returnsMatches() {
        InMemoryGit git = setupGit();
        GrepHandler handler = new GrepHandler(git, mapper);

        JsonNode args = mapper.createObjectNode().put("pattern", "secret");

        ToolResult result = handler.execute(scope(git), args);

        assertTrue(result.isSuccess());
        JsonNode data = result.data().get();
        JsonNode matches = data.get("matches");
        assertTrue(matches.size() >= 2); // At least 2 files contain "secret"

        // Check match structure
        boolean foundFoo = false;
        for (JsonNode match : matches) {
            if ("src/Foo.java".equals(match.get("path").asString())) {
                foundFoo = true;
                assertTrue(match.get("line").asInt() > 0);
                assertTrue(match.get("text").asString().contains("secret"));
            }
        }
        assertTrue(foundFoo);
    }

    @Test
    void appliesPathGlob() {
        InMemoryGit git = setupGit();
        GrepHandler handler = new GrepHandler(git, mapper);

        JsonNode args = mapper.createObjectNode().put("pattern", "secret").put("pathGlob", "src/**");

        ToolResult result = handler.execute(scope(git), args);

        assertTrue(result.isSuccess());
        JsonNode matches = result.data().get().get("matches");

        // All matches should be under src/
        for (JsonNode match : matches) {
            String path = match.get("path").asString();
            assertTrue(path.startsWith("src/"), "Expected src/ path but got: " + path);
        }
    }

    @Test
    void searchesAtBaseCommit() {
        InMemoryGit git = setupGit();
        GrepHandler handler = new GrepHandler(git, mapper);

        JsonNode args = mapper.createObjectNode().put("pattern", "password").put("side", "BASE");

        ToolResult result = handler.execute(scope(git), args);

        assertTrue(result.isSuccess());
        JsonNode matches = result.data().get().get("matches");
        // "password" only exists at HEAD, not at BASE
        assertEquals(0, matches.size());
    }

    @Test
    void searchesAtHeadCommit() {
        InMemoryGit git = setupGit();
        GrepHandler handler = new GrepHandler(git, mapper);

        JsonNode args = mapper.createObjectNode().put("pattern", "password").put("side", "HEAD");

        ToolResult result = handler.execute(scope(git), args);

        assertTrue(result.isSuccess());
        JsonNode matches = result.data().get().get("matches");
        // "password" exists at HEAD
        assertTrue(matches.size() > 0);
    }

    @Test
    void refusesOptionLikePattern() {
        InMemoryGit git = setupGit();
        GrepHandler handler = new GrepHandler(git, mapper);

        JsonNode args = mapper.createObjectNode().put("pattern", "-e malicious");

        ToolResult result = handler.execute(scope(git), args);

        assertFalse(result.isSuccess());
        assertEquals("invalid_pattern", result.error().get().code());
    }

    @Test
    void handlesUntrustedTextInMatches() {
        InMemoryGit git = InMemoryGit.of(new RepoSpec(
                List.of(new RepoSpec.CommitSpec(
                        "head", List.of(), Map.of("file.txt", "<script>alert('xss')</script>\nrm -rf /\n"), Map.of())),
                Map.of()));

        ReviewScope scope = new ReviewScope(
                JobId.of("01JDTEST00000000000000000A"), PrNumber.of(100), git.sha("head"), git.sha("head"), Set.of());

        GrepHandler handler = new GrepHandler(git, mapper);
        JsonNode args = mapper.createObjectNode().put("pattern", "script");

        ToolResult result = handler.execute(scope, args);

        assertTrue(result.isSuccess());
        JsonNode matches = result.data().get().get("matches");
        assertTrue(matches.size() > 0);
        // Untrusted text is returned as-is in a data field
        String matchText = matches.get(0).get("text").asString();
        assertTrue(matchText.contains("<script>"));
    }
}
