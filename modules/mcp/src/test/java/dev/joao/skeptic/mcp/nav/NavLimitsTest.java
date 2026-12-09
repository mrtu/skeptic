package dev.joao.skeptic.mcp.nav;

import static dev.joao.skeptic.mcp.nav.NavFixture.HANDLE;
import static dev.joao.skeptic.mcp.nav.NavFixture.HELPER;
import static dev.joao.skeptic.mcp.nav.NavFixture.RUN;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.code.CalleeResult;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.OverrideResult;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * FIX-18: cut callees and overrides say so (M3-2), the empty-result reasons name skipped files (F15-4), and
 * {@code compile_errors} reads the asked file's errors by path (M3-4).
 */
final class NavLimitsTest {
    private final NavFixture f = new NavFixture();
    private final ToolRegistry registry = f.registry();

    private JsonNode call(String tool, JsonNode args) {
        return f.ok(registry.call(f.scopeA, tool, args));
    }

    @Test
    void calleesCutAtTheResultLimitSayTheyAreTruncated() {
        f.stub.callees(
                RUN,
                new CalleeResult(
                        List.of(NavFixture.site(
                                RUN, HELPER, NavFixture.SERVICE, 7, Confidence.RESOLVED, Optional.empty(), 1)),
                        true));

        JsonNode out = call("callees", f.symbolArgs(RUN));

        assertThat(out.get("sites")).hasSize(1);
        assertThat(out.get("truncated").asBoolean()).isTrue();
        assertThat(out.get("note").asString()).contains("more calls than are listed");
    }

    @Test
    void wholeCalleesAreNotTruncated() {
        JsonNode out = call("callees", f.symbolArgs(RUN));

        assertThat(out.get("truncated").asBoolean()).isFalse();
        assertThat(out.has("note")).isFalse();
    }

    @Test
    void overridesCutAtTheResultLimitSayTheyAreTruncated() {
        f.stub.overrides(
                RUN,
                new OverrideResult(
                        List.of(f.memory.symbol(f.aHead, NavFixture.FAST_RUN).orElseThrow()), true));

        JsonNode out = call("overrides", f.symbolArgs(RUN));

        assertThat(out.get("overrides")).hasSize(1);
        assertThat(out.get("truncated").asBoolean()).isTrue();
        assertThat(out.get("note").asString()).contains("more overrides exist than are listed");
    }

    @Test
    void wholeOverridesAreNotTruncated() {
        JsonNode out = call("overrides", f.symbolArgs(RUN));

        assertThat(out.get("truncated").asBoolean()).isFalse();
    }

    @Test
    void emptyCallersAndPathsNameTheFilesTheIndexSkipped() {
        f.memory.at(f.aHead).skippedUnits(3);

        String callers =
                String.join("\n", texts(call("callers", f.symbolArgs(HANDLE)).get("emptyReasons")));
        f.stub.paths(HELPER, List.of());
        String paths = String.join(
                "\n", texts(call("paths_to_entry_points", f.symbolArgs(HELPER)).get("emptyReasons")));

        for (String reasons : List.of(callers, paths)) {
            assertThat(reasons)
                    .contains("Skipped files: 3 source files at this commit could not be indexed")
                    .contains("calls made from them are missing");
        }
    }

    @Test
    void noSkippedFilesNoSkippedReason() {
        String reasons =
                String.join("\n", texts(call("callers", f.symbolArgs(HANDLE)).get("emptyReasons")));

        assertThat(reasons).doesNotContain("Skipped files");
    }

    @Test
    void aSkippedFileIsNamedInTheSingular() {
        f.memory.at(f.aHead).skippedUnits(1);

        String reasons =
                String.join("\n", texts(call("callers", f.symbolArgs(HANDLE)).get("emptyReasons")));

        assertThat(reasons).contains("Skipped files: 1 source file at this commit could not be indexed");
    }

    @Test
    void compileErrorsOfAFileAreReadByPathSoOtherFilesNeverCrowdThemOut() {
        RepoPath first = RepoPath.of("src/main/java/io/x/A.java");
        RepoPath late = RepoPath.of("src/main/java/io/x/Z.java");
        List<CompileErrorSource.CompileError> head = new ArrayList<>();
        for (int i = 1; i <= 5_001; i++) {
            head.add(new CompileErrorSource.CompileError(first, i, "error " + i));
        }
        head.add(new CompileErrorSource.CompileError(late, 4, "late error"));
        f.compileErrors.put(f.aHead, head);

        JsonNode out = call("compile_errors", f.args().put("path", late.value()));

        assertThat(out.get("errors")).hasSize(1);
        assertThat(out.get("errors").get(0).get("message").asString()).isEqualTo("late error");
        assertThat(out.get("truncated").asBoolean()).isFalse();
        assertThat(out.get("path").asString()).isEqualTo(late.value());
    }

    @Test
    void theEarlierPortWithoutAPathStillServesTheTool() {
        ToolRegistry plain = dev.joao.skeptic.mcp.read.ReadTools.createRegistry(
                new dev.joao.skeptic.core.testing.InMemoryPrSnapshots(),
                new dev.joao.skeptic.core.testing.InMemoryFactsStore(),
                f.git,
                f.mapper);
        RepoPath service = RepoPath.of(NavFixture.SERVICE);
        RepoPath other = RepoPath.of("src/main/java/io/x/Other.java");
        CompileErrorSource legacy = (commit, limit) -> commit.equals(f.aHead)
                ? List.of(
                        new CompileErrorSource.CompileError(other, 2, "in other"),
                        new CompileErrorSource.CompileError(service, 3, "in service"))
                : List.of();
        NavTools.register(plain, f.intel, f.facts, f.git, Optional.of(legacy), f.mapper, false);

        ToolResult result = plain.call(f.scopeA, "compile_errors", f.args().put("path", NavFixture.SERVICE));

        JsonNode errors = f.ok(result).get("errors");
        assertThat(errors).hasSize(1);
        assertThat(errors.get(0).get("message").asString()).isEqualTo("in service");
        assertThat(legacy.errors(f.aHead, Optional.of(service), 1))
                .extracting(CompileErrorSource.CompileError::line)
                .containsExactly(3);
        assertThat(legacy.errors(f.aHead, Optional.empty(), 5)).hasSize(2);
    }

    private static List<String> texts(JsonNode array) {
        List<String> out = new ArrayList<>();
        array.forEach(n -> out.add(n.asString()));
        return out;
    }
}
