package dev.joao.skeptic.overlay.apply;

import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.overlay.internal.apply.CliArgs;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Every command line of the overlay write-back (DESIGN §1.5, §10), in one place, so WF-6 runs exactly these and follows
 * the builder when its arguments change. Builds {@link ProcessSpec}s and never runs them.
 *
 * <ul>
 *   <li>Each is an argument array with the configured absolute executable, run in {@code repo-overlays} with
 *       {@code OVERLAY_CHECKOUT_BASE} set explicitly.
 *   <li>Every value from a proposal is one argument, and is refused with {@link UnsafeArgumentException} before any
 *       spec exists when it is blank, starts with {@code -}, or holds a line break, a NUL, a control or an invisible
 *       format character.
 *   <li>Git is only ever asked for {@code status --porcelain} and {@code add -- <paths>}: nothing here pushes, and no
 *       command names a remote.
 * </ul>
 */
public final class OverlayCommands {
    /** The overlay repository Skeptic writes to. */
    public static final String REPO = "netspring";

    private final OverlayPaths paths;

    public OverlayCommands(OverlayPaths paths) {
        this.paths = paths;
    }

    /**
     * The configured executables and directories, all absolute.
     *
     * @param overlay {@code repo-overlays/bin/overlay}
     * @param gCommit the user's {@code g_commit}
     * @param git the git executable
     * @param repoOverlays the {@code repo-overlays} working tree, where every command runs
     * @param checkoutBase the directory holding the overlay checkouts, as {@code OVERLAY_CHECKOUT_BASE}
     */
    public record OverlayPaths(Path overlay, Path gCommit, Path git, Path repoOverlays, Path checkoutBase) {
        public OverlayPaths {
            for (Path p : List.of(overlay, gCommit, git, repoOverlays, checkoutBase)) {
                if (!p.isAbsolute()) {
                    throw new IllegalArgumentException("not an absolute path: " + p);
                }
            }
        }
    }

    /** {@code overlay status netspring}: exit 1 when the checkout and {@code repo-overlays} differ. */
    public ProcessSpec status() {
        return overlay("status", REPO);
    }

    /** {@code git -C <repo-overlays> status --porcelain}: any output means the tree is not clean. */
    public ProcessSpec repoStatus() {
        return spec(List.of(paths.git().toString(), "-C", paths.repoOverlays().toString(), "status", "--porcelain"));
    }

    /** {@code overlay learn netspring <module> <question> <file>..}. */
    public ProcessSpec learn(String module, String question, List<RepoPath> files) {
        if (files.isEmpty()) {
            throw new UnsafeArgumentException("learn needs at least one file");
        }
        List<String> args = new ArrayList<>(List.of("learn", REPO, arg("module", module), arg("question", question)));
        files.forEach(f -> args.add(arg("file", f.value())));
        return overlay(args);
    }

    /**
     * {@code overlay flow} in the version 1 form of overlay format P4: {@code --name}, {@code --entry} and
     * {@code --id-steps}, with {@code --replace} only when the user chose it. <b>Provisional:</b> the builder branch
     * {@code skeptic-format-v1} that adds these is not merged, so WF-6 checks this against it before running it.
     */
    public ProcessSpec flow(
            String module,
            Optional<String> question,
            String name,
            SymbolId entry,
            List<SymbolId> steps,
            boolean replace) {
        if (steps.isEmpty()) {
            throw new UnsafeArgumentException("a flow needs at least one step");
        }
        List<String> args = new ArrayList<>(List.of("flow", REPO, arg("module", module)));
        args.add(arg("question", question.orElse(name)));
        args.addAll(List.of("--name", arg("name", name), "--entry", arg("entry", entry.value())));
        if (replace) {
            args.add("--replace");
        }
        args.add("--id-steps");
        steps.forEach(s -> args.add(arg("step", s.value())));
        return overlay(args);
    }

    /** {@code overlay flag netspring <module> <entry name> <note>}, the note citing its {@code file:line}. */
    public ProcessSpec flag(String module, String entryName, String note) {
        return overlay("flag", REPO, arg("module", module), arg("entry", entryName), arg("note", note));
    }

    /**
     * {@code overlay findings import <jsonl> --repo netspring --module M --pass skeptic-pr<N>-<date> --agent-id <id>},
     * one per job and module.
     */
    public ProcessSpec findingsImport(Path jsonl, String module, PrNumber pr, LocalDate date, String agentId) {
        if (!jsonl.isAbsolute()) {
            throw new UnsafeArgumentException("the findings file must be an absolute path");
        }
        return overlay(
                "findings",
                "import",
                arg("findings file", jsonl.toString()),
                "--repo",
                REPO,
                "--module",
                arg("module", module),
                "--pass",
                pass(pr, date),
                "--agent-id",
                arg("agent id", agentId));
    }

    /** {@code overlay push netspring}: copies the checkout's overlay files into {@code repo-overlays}, no commit. */
    public ProcessSpec push() {
        return overlay("push", REPO);
    }

    /** {@code git -C <repo-overlays> add -- <path>..}, exactly the paths written, never {@code -A} or {@code .}. */
    public ProcessSpec add(List<String> written) {
        if (written.isEmpty()) {
            throw new UnsafeArgumentException("git add needs the paths written");
        }
        List<String> args = new ArrayList<>(
                List.of(paths.git().toString(), "-C", paths.repoOverlays().toString(), "add", "--"));
        for (String path : written) {
            try {
                args.add(arg("path", RepoPath.of(path).value()));
            } catch (IllegalArgumentException e) {
                throw new UnsafeArgumentException("path " + path + " is not a relative path inside repo-overlays");
            }
        }
        return spec(args);
    }

    /** {@code g_commit -m <message>} in {@code repo-overlays}. */
    public ProcessSpec commit(String message) {
        return spec(List.of(paths.gCommit().toString(), "-m", arg("message", message)));
    }

    /** {@code skeptic: overlay updates from PR #<N> (<k> findings, <j> flows, ...)}, naming only kinds applied. */
    public static String commitMessage(PrNumber pr, int findings, int learns, int flows, int flags) {
        List<String> parts = new ArrayList<>();
        count(parts, findings, "finding");
        count(parts, learns, "question");
        count(parts, flows, "flow");
        count(parts, flags, "flag");
        return "skeptic: overlay updates from PR #" + pr.value()
                + (parts.isEmpty() ? "" : " (" + String.join(", ", parts) + ")");
    }

    /** {@code skeptic-pr<N>-<date>}, the findings import's pass. */
    public static String pass(PrNumber pr, LocalDate date) {
        return "skeptic-pr" + pr.value() + "-" + date;
    }

    private static void count(List<String> parts, int n, String noun) {
        if (n > 0) {
            parts.add(n + " " + noun + (n == 1 ? "" : "s"));
        }
    }

    private static String arg(String label, String value) {
        Optional<String> problem = CliArgs.problem(value);
        if (problem.isPresent()) {
            throw new UnsafeArgumentException(label + " " + problem.get());
        }
        return value;
    }

    private ProcessSpec overlay(String... args) {
        return overlay(List.of(args));
    }

    private ProcessSpec overlay(List<String> args) {
        List<String> command = new ArrayList<>();
        command.add(paths.overlay().toString());
        command.addAll(args);
        return spec(command);
    }

    private ProcessSpec spec(List<String> command) {
        return ProcessSpec.of(command)
                .in(paths.repoOverlays())
                .env(Map.of("OVERLAY_CHECKOUT_BASE", paths.checkoutBase().toString()))
                .build();
    }
}
