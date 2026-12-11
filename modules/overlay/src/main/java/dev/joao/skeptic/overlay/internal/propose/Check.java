package dev.joao.skeptic.overlay.internal.propose;

import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.overlay.propose.Conflict;
import dev.joao.skeptic.overlay.propose.ProposalContext;
import dev.joao.skeptic.overlay.propose.ProposalSources;
import dev.joao.skeptic.overlay.propose.Validation;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * One validation run: the overlay commit it checks at (the checkout's head, as found in Skeptic's main clone), whether
 * that commit is indexed, file lines read once, and what the validators found.
 */
final class Check {
    final ProposalSources sources;
    final ProposalContext context;
    final String module;
    final boolean replace;
    final List<String> problems = new ArrayList<>();
    final List<String> notRun = new ArrayList<>();
    final List<Conflict> conflicts = new ArrayList<>();
    final Map<String, String> shown = new LinkedHashMap<>();
    final Fields fields = new Fields(problems);
    Optional<String> normalized = Optional.empty();

    private final Optional<CommitSha> overlay;
    private final Optional<String> indexProblem;
    private final Map<String, Lines> files = new HashMap<>();
    private boolean indexNoted;

    Check(ProposalSources sources, ProposalContext context, String module, boolean replace) {
        this.sources = sources;
        this.context = context;
        this.module = module;
        this.replace = replace;
        Optional<CommitSha> head = sources.head().head();
        Optional<CommitSha> found = head.flatMap(h -> sources.git().resolve(h.hex() + "^{commit}"));
        if (head.isEmpty()) {
            notRun.add("the overlay checkout's head can't be read, so nothing was checked against the overlay. Check"
                    + " the checkout, then validate again");
        } else if (found.isEmpty()) {
            notRun.add("the overlay commit " + head.get().shortHex() + " is not in Skeptic's clone, so nothing was"
                    + " checked against it. Fetch, then validate again");
        }
        this.overlay = found;
        this.indexProblem = found.flatMap(this::indexProblem);
    }

    private Optional<String> indexProblem(CommitSha commit) {
        try {
            Optional<IndexStatus> status = sources.facts().status(commit);
            if (status.isEmpty()) {
                return Optional.of("is not indexed");
            }
            if (status.get().state() != IndexStatus.State.READY) {
                return Optional.of("is " + status.get().state().name().toLowerCase(java.util.Locale.ROOT));
            }
            return Optional.empty();
        } catch (RuntimeException e) {
            return Optional.of("can't be read from the index (" + e.getClass().getSimpleName() + ")");
        }
    }

    /** The overlay commit, when the checks that read it can run. */
    Optional<CommitSha> overlay() {
        return overlay;
    }

    /**
     * Whether the overlay commit is indexed and ready. When it is not, notes once that {@code what} did not run, so
     * the validation is incomplete and runs again on approve.
     */
    boolean indexed(String what) {
        if (overlay.isEmpty()) {
            return false;
        }
        if (indexProblem.isEmpty()) {
            return true;
        }
        if (!indexNoted) {
            indexNoted = true;
            notRun.add("the overlay commit " + overlay.get().shortHex() + " " + indexProblem.get() + ", so " + what
                    + " did not run. They run again on approve");
        }
        return false;
    }

    /** Records existing content the proposal duplicates, replaced when the user chose to. */
    void conflict(String what, String existing) {
        conflicts.add(new Conflict(what, existing, replace));
    }

    Validation result() {
        return new Validation(overlay, problems, notRun, conflicts, normalized, shown);
    }

    /** The lines of a file at a commit, read once per run. */
    Lines lines(CommitSha commit, RepoPath path) {
        return files.computeIfAbsent(commit.hex() + ":" + path.value(), k -> read(commit, path));
    }

    private Lines read(CommitSha commit, RepoPath path) {
        OptionalLong size = sources.git().blobSize(commit, path);
        if (size.isEmpty()) {
            return new Lines.Missing();
        }
        if (size.getAsLong() > sources.limits().fileBytes()) {
            return new Lines.TooLarge(size.getAsLong());
        }
        Optional<byte[]> bytes = sources.git().blob(commit, path);
        if (bytes.isEmpty()) {
            return new Lines.Missing();
        }
        for (byte b : bytes.get()) {
            if (b == 0) {
                return new Lines.Binary();
            }
        }
        String text = new String(bytes.get(), StandardCharsets.UTF_8);
        List<String> lines = new ArrayList<>(List.of(text.split("\n", -1)));
        if (!lines.isEmpty() && lines.getLast().isEmpty()) {
            lines.removeLast();
        }
        return new Lines.Text(lines);
    }

    /** A file's lines at a commit, or why there are none. */
    sealed interface Lines {
        record Missing() implements Lines {}

        record TooLarge(long bytes) implements Lines {}

        record Binary() implements Lines {}

        record Text(List<String> lines) implements Lines {
            public Text {
                lines = List.copyOf(lines);
            }

            /** The 1-based line, when the file has it. */
            Optional<String> line(int number) {
                return number >= 1 && number <= lines.size() ? Optional.of(lines.get(number - 1)) : Optional.empty();
            }
        }
    }

    /** Why a file can't be cited, for a message, or empty when it can. */
    static Optional<String> unreadable(Lines lines) {
        return switch (lines) {
            case Lines.Missing m -> Optional.of("does not exist");
            case Lines.TooLarge t -> Optional.of("is too large to compare (" + t.bytes() + " bytes)");
            case Lines.Binary b -> Optional.of("is a binary file");
            case Lines.Text t -> Optional.empty();
        };
    }
}
