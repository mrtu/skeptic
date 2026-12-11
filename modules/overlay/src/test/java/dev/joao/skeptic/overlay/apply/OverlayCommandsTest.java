package dev.joao.skeptic.overlay.apply;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.process.ProcessSpec;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The overlay CLI's command lines: their exact arguments, and agent text only ever as one checked argument. */
class OverlayCommandsTest {
    static final Path OVERLAY = Path.of("/opt/repo-overlays/bin/overlay");
    static final Path G_COMMIT = Path.of("/opt/bin/g_commit");
    static final Path GIT = Path.of("/usr/bin/git");
    static final Path REPO = Path.of("/opt/repo-overlays");
    static final Path BASE = Path.of("/opt/checkouts");

    private final OverlayCommands commands =
            new OverlayCommands(new OverlayCommands.OverlayPaths(OVERLAY, G_COMMIT, GIT, REPO, BASE));

    private static void runsInRepoOverlaysWithTheCheckoutBase(ProcessSpec spec) {
        assertThat(spec.workingDirectory()).isEqualTo(REPO);
        assertThat(spec.environment()).containsEntry("OVERLAY_CHECKOUT_BASE", BASE.toString());
    }

    @Test
    void statusCommands() {
        assertThat(commands.status().command()).containsExactly(OVERLAY.toString(), "status", "netspring");
        assertThat(commands.repoStatus().command())
                .containsExactly(GIT.toString(), "-C", REPO.toString(), "status", "--porcelain");
        runsInRepoOverlaysWithTheCheckoutBase(commands.status());
        runsInRepoOverlaysWithTheCheckoutBase(commands.repoStatus());
    }

    @Test
    void learn() {
        ProcessSpec spec = commands.learn(
                "svc", "how is an order saved?", List.of(RepoPath.of("svc/A.java"), RepoPath.of("svc/B.java")));

        assertThat(spec.command())
                .containsExactly(
                        OVERLAY.toString(),
                        "learn",
                        "netspring",
                        "svc",
                        "how is an order saved?",
                        "svc/A.java",
                        "svc/B.java");
        runsInRepoOverlaysWithTheCheckoutBase(spec);
    }

    @Test
    void flowInTheVersionOneForm() {
        ProcessSpec spec = commands.flow(
                "web",
                Optional.empty(),
                "Save an order",
                SymbolId.of("web.Api#post(svc.Order)"),
                List.of(SymbolId.of("svc.S#save(svc.Order)")),
                false);
        ProcessSpec replacing = commands.flow(
                "web",
                Optional.of("how is an order saved?"),
                "Save an order",
                SymbolId.of("web.Api#post(svc.Order)"),
                List.of(SymbolId.of("svc.S#save(svc.Order)")),
                true);

        assertThat(spec.command())
                .containsExactly(
                        OVERLAY.toString(),
                        "flow",
                        "netspring",
                        "web",
                        "Save an order",
                        "--name",
                        "Save an order",
                        "--entry",
                        "web.Api#post(svc.Order)",
                        "--id-steps",
                        "svc.S#save(svc.Order)");
        assertThat(replacing.command())
                .contains("how is an order saved?", "--replace")
                .doesNotContain("-A");
    }

    @Test
    void flag() {
        assertThat(commands.flag("svc", "svc.OrderService.save", "Writes first, OrderService.java:4")
                        .command())
                .containsExactly(
                        OVERLAY.toString(),
                        "flag",
                        "netspring",
                        "svc",
                        "svc.OrderService.save",
                        "Writes first, OrderService.java:4");
    }

    @Test
    void findingsImport() {
        ProcessSpec spec = commands.findingsImport(
                Path.of("/tmp/f.jsonl"),
                "svc",
                PrNumber.of(42),
                LocalDate.of(2026, 12, 11),
                "01JD0000000000000000000000");

        assertThat(spec.command())
                .containsExactly(
                        OVERLAY.toString(),
                        "findings",
                        "import",
                        "/tmp/f.jsonl",
                        "--repo",
                        "netspring",
                        "--module",
                        "svc",
                        "--pass",
                        "skeptic-pr42-2026-12-11",
                        "--agent-id",
                        "01JD0000000000000000000000");
        assertThatThrownBy(() -> commands.findingsImport(
                        Path.of("f.jsonl"), "svc", PrNumber.of(42), LocalDate.of(2026, 12, 11), "x"))
                .isInstanceOf(UnsafeArgumentException.class);
    }

    @Test
    void pushAddAndCommit() {
        assertThat(commands.push().command()).containsExactly(OVERLAY.toString(), "push", "netspring");
        assertThat(commands.add(List.of("netspring/svc/.ai/meta.json")).command())
                .containsExactly(GIT.toString(), "-C", REPO.toString(), "add", "--", "netspring/svc/.ai/meta.json");
        assertThat(commands.commit("skeptic: overlay updates from PR #42 (1 flow)")
                        .command())
                .containsExactly(G_COMMIT.toString(), "-m", "skeptic: overlay updates from PR #42 (1 flow)");
        runsInRepoOverlaysWithTheCheckoutBase(commands.commit("m"));
    }

    @Test
    void addTakesOnlyPathsWritten() {
        assertThatThrownBy(() -> commands.add(List.of())).isInstanceOf(UnsafeArgumentException.class);
        assertThatThrownBy(() -> commands.add(List.of("."))).isInstanceOf(UnsafeArgumentException.class);
        assertThatThrownBy(() -> commands.add(List.of("-A"))).isInstanceOf(UnsafeArgumentException.class);
        assertThatThrownBy(() -> commands.add(List.of("../x"))).isInstanceOf(UnsafeArgumentException.class);
        assertThatThrownBy(() -> commands.add(List.of("/etc/passwd"))).isInstanceOf(UnsafeArgumentException.class);
    }

    @Test
    void noGitCommandPushesOrNamesARemote() {
        List<ProcessSpec> all = List.of(
                commands.status(),
                commands.repoStatus(),
                commands.learn("svc", "q?", List.of(RepoPath.of("svc/A.java"))),
                commands.flag("svc", "A.b", "n a.java:1"),
                commands.push(),
                commands.add(List.of("netspring/svc/.ai/index.json")),
                commands.commit("m"));

        assertThat(all.stream().filter(s -> s.executable().equals(GIT.toString())))
                .isNotEmpty()
                .allSatisfy(s -> assertThat(s.command()).doesNotContain("push", "remote", "origin", "fetch", "pull"));
    }

    @Test
    void commitMessageNamesWhatWasApplied() {
        assertThat(OverlayCommands.commitMessage(PrNumber.of(42), 3, 0, 1, 2))
                .isEqualTo("skeptic: overlay updates from PR #42 (3 findings, 1 flow, 2 flags)");
        assertThat(OverlayCommands.commitMessage(PrNumber.of(42), 0, 1, 0, 0))
                .isEqualTo("skeptic: overlay updates from PR #42 (1 question)");
        assertThat(OverlayCommands.commitMessage(PrNumber.of(42), 0, 0, 0, 0))
                .isEqualTo("skeptic: overlay updates from PR #42");
    }

    @Test
    void pathsMustBeAbsolute() {
        assertThatThrownBy(() -> new OverlayCommands.OverlayPaths(Path.of("overlay"), G_COMMIT, GIT, REPO, BASE))
                .isInstanceOf(IllegalArgumentException.class);
    }

    /** Notes the agent may write that a shell or an option parser would read as more than text. */
    @ParameterizedTest
    @ValueSource(strings = {"see --repo x, a.java:1", "$(rm -rf ~) a.java:1", "`id` a.java:1", "a.java:1; ls"})
    void hostileTextIsOneArgument(String note) {
        List<Function<String, ProcessSpec>> uses = List.of(
                text -> commands.flag("svc", "A.b", text),
                text -> commands.learn("svc", text, List.of(RepoPath.of("svc/A.java"))),
                text -> commands.flow(
                        "web", Optional.of(text), text, SymbolId.of("a.B#c()"), List.of(SymbolId.of("a.B#d()")), false),
                text -> commands.commit(text));

        for (Function<String, ProcessSpec> use : uses) {
            List<String> command = use.apply(note).command();
            assertThat(command).contains(note);
            assertThat(command.stream().filter(arg -> arg.contains("--repo x") || arg.contains("rm -rf")))
                    .allSatisfy(arg -> assertThat(arg).isEqualTo(note));
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "-x a.java:1",
                "--repo=x",
                "two\nlines a.java:1",
                "nul\0 a.java:1",
                "  ",
                "",
                "bidi‮ a.java:1",
                "cr\r a.java:1",
                "sep  a.java:1"
            })
    void unsafeTextIsRefusedBeforeAnySpecExists(String value) {
        assertThatThrownBy(() -> commands.flag("svc", "A.b", value)).isInstanceOf(UnsafeArgumentException.class);
        assertThatThrownBy(() -> commands.flag(value, "A.b", "n a.java:1")).isInstanceOf(UnsafeArgumentException.class);
        assertThatThrownBy(() -> commands.flag("svc", value, "n a.java:1")).isInstanceOf(UnsafeArgumentException.class);
        assertThatThrownBy(() -> commands.learn("svc", value, List.of(RepoPath.of("a"))))
                .isInstanceOf(UnsafeArgumentException.class);
        assertThatThrownBy(() -> commands.commit(value)).isInstanceOf(UnsafeArgumentException.class);
        assertThatThrownBy(() -> commands.findingsImport(Path.of("/f"), "svc", PrNumber.of(1), LocalDate.EPOCH, value))
                .isInstanceOf(UnsafeArgumentException.class);
    }

    @Test
    void aRepositoryPathStartingWithADashIsRefused() {
        assertThatThrownBy(() -> commands.learn("svc", "q?", List.of(RepoPath.of("-rf"))))
                .isInstanceOf(UnsafeArgumentException.class);
    }
}
