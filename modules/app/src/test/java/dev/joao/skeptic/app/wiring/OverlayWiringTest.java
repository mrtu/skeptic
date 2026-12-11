package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.app.api.jobs.GateHandlerConfig;
import dev.joao.skeptic.app.api.overlay.OverlayFeature;
import dev.joao.skeptic.app.mcp.McpJson;
import dev.joao.skeptic.app.mcp.RejectingProposalSink;
import dev.joao.skeptic.app.wiring.OverlayWiring.OverlayProperties;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.overlay.OverlayQuery;
import dev.joao.skeptic.core.overlay.ProposalKind;
import dev.joao.skeptic.core.overlay.ProposalSink;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import dev.joao.skeptic.mcp.read.ToolResult;
import dev.joao.skeptic.mcp.submit.SubmitTools;
import dev.joao.skeptic.overlay.apply.OverlayCommands;
import dev.joao.skeptic.overlay.propose.Proposals;
import dev.joao.skeptic.overlay.propose.StoredProposal;
import dev.joao.skeptic.overlay.read.OverlayReader;
import dev.joao.skeptic.overlay.read.OverlaySurfaces;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@link OverlayWiring}: the overlay off, and saying why, without a checkout. With a synthetic one (a temporary
 * directory, never the real checkout) the reader is the {@code OverlayQuery}, OVL-2's store is the
 * {@code ProposalSink} the MCP overlay tools reach, and the write-back commands are built from the configured paths.
 */
class OverlayWiringTest {

    /** A checkout, {@code repo-overlays} and fake executables that are never run, in one temporary directory. */
    static final class Tree {
        static final InMemoryGit GIT = InMemoryGit.of(RepoSpec.builder()
                .commit("overlay", List.of(), Map.of("svc/OrderService.java", "package svc;\nclass OrderService {}\n"))
                .build());
        static final Path ROOT = create();

        static Path checkout() {
            return ROOT.resolve("base").resolve("netspring");
        }

        static Path repoOverlays() {
            return ROOT.resolve("repo-overlays");
        }

        private static Path create() {
            try {
                Path root = Files.createTempDirectory("skeptic-overlay-wiring");
                Path checkout = root.resolve("base").resolve("netspring");
                write(checkout.resolve(".git/HEAD"), GIT.sha("overlay").hex() + "\n");
                String hash = GIT.sha("overlay").hex();
                write(checkout.resolve("svc/.ai/meta.json"), """
                        {"scope": {"path": "svc"}, "status": {"sourceHash": "%s"}}
                        """.formatted(hash));
                executable(root.resolve("repo-overlays/bin/overlay"));
                executable(root.resolve("bin/g_commit"));
                executable(root.resolve("bin/git"));
                return root;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }

        static void write(Path file, String text) throws IOException {
            Files.createDirectories(file.getParent());
            Files.writeString(file, text);
        }

        static void executable(Path file) throws IOException {
            write(file, "#!/bin/sh\nexit 99\n");
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        }
    }

    @Nested
    @SpringBootTest(properties = GateHandlerConfig.NO_GH)
    @AutoConfigureMockMvc
    @ActiveProfiles("test")
    class WithoutACheckoutTest {

        @Autowired
        ApplicationContext context;

        @Autowired
        MockMvcTester mvc;

        @Autowired
        McpWiring.Ports ports;

        @Autowired
        DataSource dataSource;

        @Test
        void theOverlayIsOffAndSaysWhy() {
            OverlayFeature feature = context.getBean(OverlayFeature.class);
            assertThat(feature.on()).isFalse();
            assertThat(feature.off()).contains("skeptic.overlay.checkout is not set");
            assertThat(context.getBeansOfType(OverlayQuery.class)).isEmpty();
            assertThat(context.getBeansOfType(Proposals.class)).isEmpty();
            assertThat(context.getBeansOfType(OverlayCommands.class)).isEmpty();
            assertThat(ports.proposals()).isInstanceOf(RejectingProposalSink.class);

            Api.Response off = new Api(mvc).get("/api/overlay/proposals", "/api/overlay/proposals");
            assertThat(off.status()).isEqualTo(503);
            assertThat(off.json().get("code").asString()).isEqualTo("OVERLAY_OFF");
            assertThat(off.json().get("detail").asString()).contains("skeptic.overlay.checkout is not set");
            assertThat(new Api(mvc)
                            .post("/api/overlay/proposals/{id}/approve", "/api/overlay/proposals/x/approve", null)
                            .status())
                    .isEqualTo(503);
        }

        @Test
        void theSchemaMigratesAnyway() {
            Integer rows =
                    new JdbcTemplate(dataSource).queryForObject("SELECT COUNT(*) FROM overlay_proposal", Integer.class);
            assertThat(rows).isZero();
        }
    }

    @Nested
    @SpringBootTest(properties = GateHandlerConfig.NO_GH)
    @ActiveProfiles("test")
    @Import(WithACheckoutTest.Git.class)
    class WithACheckoutTest {

        @DynamicPropertySource
        static void overlay(DynamicPropertyRegistry registry) {
            registry.add("skeptic.overlay.checkout", () -> Tree.checkout().toString());
            registry.add(
                    "skeptic.overlay.repo-overlays", () -> Tree.repoOverlays().toString());
            registry.add(
                    "skeptic.overlay.g-commit",
                    () -> Tree.ROOT.resolve("bin/g_commit").toString());
            registry.add(
                    "skeptic.overlay.git", () -> Tree.ROOT.resolve("bin/git").toString());
        }

        /** The main clone in memory, so nothing here runs git. */
        @TestConfiguration(proxyBeanMethods = false)
        static class Git {
            @Bean
            @Primary
            InMemoryGit overlayWiringGit() {
                return Tree.GIT;
            }
        }

        @Autowired
        ApplicationContext context;

        @Autowired
        McpWiring.Ports ports;

        @Autowired
        McpJson json;

        @Autowired
        Proposals proposals;

        @Test
        void theReaderIsTheOverlayAndTheStoreTheSink() {
            assertThat(context.getBean(OverlayFeature.class).on()).isTrue();
            assertThat(context.getBean(OverlayFeature.class).writes()).isTrue();
            OverlayQuery query = context.getBean(OverlayQuery.class);
            assertThat(query).isInstanceOf(OverlayReader.class).isSameAs(context.getBean(OverlaySurfaces.class));
            assertThat(query.moduleOf(dev.joao.skeptic.core.model.RepoPath.of("svc/OrderService.java")))
                    .contains("svc");
            assertThat(ports.proposals()).isSameAs(proposals).isInstanceOf(ProposalSink.class);
            assertThat(context.getBeansOfType(ProposalSink.class)).hasSize(1);
        }

        @Test
        void theOverlayToolsReachTheStore() {
            ToolRegistry registry = new MapRegistry();
            SubmitTools.register(registry, NO_SUBMISSIONS, ports.proposals(), Tree.GIT, Tree.GIT, json.mapper(), true);
            CommitSha overlay = Tree.GIT.sha("overlay");
            ReviewScope scope = new ReviewScope(
                    JobId.of("01JF0000000000000000000000"), PrNumber.of(8801), overlay, overlay, Set.of());
            ObjectNode flag = json.mapper()
                    .createObjectNode()
                    .put("module", "svc")
                    .put("symbol", "svc.OrderService")
                    .put("note", "Never saves, svc/OrderService.java:2");

            ToolResult result = registry.call(scope, "overlay_flag", flag);

            assertThat(result.error()).isEmpty();
            JsonNode out = result.data().orElseThrow();
            assertThat(out.path("status").asString()).as(out.toString()).isEqualTo("queued");
            StoredProposal stored = proposals.forPr(PrNumber.of(8801)).getFirst();
            assertThat(stored.id()).isEqualTo(out.path("id").asString());
            assertThat(stored.kind()).isEqualTo(ProposalKind.FLAG);
            assertThat(stored.context().job()).contains(scope.job());
            assertThat(stored.validation().checkedAt())
                    .as("validated at the checkout's head, read from .git/HEAD")
                    .contains(overlay);
            assertThat(stored.validation().notRun())
                    .as("the overlay commit is not indexed")
                    .isNotEmpty();
        }

        @Test
        void theWriteBackCommandsUseTheConfiguredPaths() {
            OverlayCommands commands = context.getBean(OverlayCommands.class);
            var status = commands.status();
            assertThat(status.command().getFirst())
                    .isEqualTo(Tree.repoOverlays().resolve("bin/overlay").toString());
            assertThat(status.workingDirectory()).isEqualTo(Tree.repoOverlays());
            assertThat(status.environment())
                    .containsEntry(
                            "OVERLAY_CHECKOUT_BASE", Tree.checkout().getParent().toString());
            assertThat(commands.repoStatus().command().getFirst())
                    .isEqualTo(Tree.ROOT.resolve("bin/git").toString());
        }

        private static final dev.joao.skeptic.core.finding.SubmissionSink NO_SUBMISSIONS =
                new dev.joao.skeptic.core.testing.InMemoryFindings(
                        Tree.GIT, Tree.GIT, new dev.joao.skeptic.core.id.UlidGenerator(java.time.Clock.systemUTC()));
    }

    /**
     * Handlers by name, called as registered: enough to show the wiring's sink behind the overlay tools. The real
     * registry is the mcp module's internal one, which the app may not use.
     */
    static final class MapRegistry implements ToolRegistry {
        private final java.util.Map<String, dev.joao.skeptic.mcp.read.ToolHandler> handlers =
                new java.util.LinkedHashMap<>();

        @Override
        public void register(
                String name,
                JsonNode inputSchema,
                JsonNode outputSchema,
                dev.joao.skeptic.mcp.read.ToolHandler handler) {
            handlers.put(name, handler);
        }

        @Override
        public Set<String> listTools() {
            return handlers.keySet();
        }

        @Override
        public ToolResult call(ReviewScope scope, String toolName, JsonNode args) {
            return handlers.get(toolName).execute(scope, args);
        }

        @Override
        public java.util.Optional<JsonNode> getInputSchema(String toolName) {
            return java.util.Optional.empty();
        }

        @Override
        public java.util.Optional<JsonNode> getOutputSchema(String toolName) {
            return java.util.Optional.empty();
        }
    }

    // ---------------------------------------------------------------- properties and the on/off decision

    @Test
    void everyPathMustBeAbsolute(@TempDir Path dir) {
        for (String name : List.of("checkout", "repo-overlays", "cli", "g-commit", "git")) {
            Path relative = Path.of("relative/" + name);
            assertThatThrownBy(() -> new OverlayProperties(
                            name.equals("checkout") ? relative : dir,
                            name.equals("repo-overlays") ? relative : null,
                            name.equals("cli") ? relative : null,
                            name.equals("g-commit") ? relative : null,
                            name.equals("git") ? relative : dir))
                    .as(name)
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessage("skeptic.overlay." + name + " must be an absolute path: " + relative);
        }
    }

    @Test
    void aMissingCheckoutTurnsTheOverlayOffWithTheReason(@TempDir Path dir) {
        Path gone = dir.resolve("netspring");
        OverlayFeature feature = OverlayWiring.feature(props(gone, null, null, null, Path.of("/bin/sh")));
        assertThat(feature.on()).isFalse();
        assertThat(feature.off()).contains("skeptic.overlay.checkout " + gone + " is not a directory");
        assertThat(feature.writes()).isFalse();
    }

    @Test
    void writesNeedEveryPathUsable(@TempDir Path dir) throws IOException {
        Path checkout = Files.createDirectories(dir.resolve("base/netspring"));
        Path repo = Files.createDirectories(dir.resolve("repo-overlays"));
        Tree.executable(repo.resolve("bin/overlay"));
        Path gCommit = dir.resolve("g_commit");
        Tree.executable(gCommit);
        Path git = dir.resolve("git");
        Tree.executable(git);

        assertThat(OverlayWiring.feature(props(checkout, repo, null, gCommit, git))
                        .writes())
                .isTrue();
        assertThat(OverlayWiring.feature(props(checkout, null, null, gCommit, git))
                        .writesOff())
                .contains("skeptic.overlay.repo-overlays is not set");
        assertThat(OverlayWiring.feature(props(checkout, repo, null, null, git)).writesOff())
                .contains("skeptic.overlay.g-commit is not set");
        Path notExecutable = dir.resolve("plain");
        Files.writeString(notExecutable, "x");
        assertThat(OverlayWiring.feature(props(checkout, repo, notExecutable, gCommit, git))
                        .writesOff())
                .contains("skeptic.overlay.cli " + notExecutable + " is not an executable file");
        assertThat(OverlayWiring.feature(props(checkout, repo, null, notExecutable, git))
                        .writesOff())
                .contains("skeptic.overlay.g-commit " + notExecutable + " is not an executable file");
        assertThat(OverlayWiring.feature(props(checkout, repo, null, gCommit, notExecutable))
                        .writesOff())
                .contains("skeptic.overlay.git " + notExecutable + " is not an executable file");

        Path other = Files.createDirectories(dir.resolve("base/elsewhere"));
        OverlayFeature named = OverlayWiring.feature(props(other, repo, null, gCommit, git));
        assertThat(named.on()).as("the reader does not care about the name").isTrue();
        assertThat(named.writesOff()).hasValueSatisfying(why -> assertThat(why).contains("must be named netspring"));
    }

    private static OverlayProperties props(
            Path checkout, @Nullable Path repo, @Nullable Path cli, @Nullable Path gCommit, Path git) {
        return new OverlayProperties(checkout, repo, cli, gCommit, git);
    }
}
