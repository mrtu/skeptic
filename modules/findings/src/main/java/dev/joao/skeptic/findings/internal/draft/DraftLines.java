package dev.joao.skeptic.findings.internal.draft;

import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.anchors.Heads;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Where a draft comment may sit: a text file the PR changed at the draft's head, on the side that has it, with its
 * lines inside the file. The lines' text is hashed as an anchor's is, so an outdated draft can be carried with FIN-2's
 * remap. The changed files of the last few heads are kept, so saving a draft again does not run {@code git diff}.
 */
final class DraftLines {
    static final int HEADS_KEPT = 4;

    private final GitObjects git;
    private final DiffSource diffs;
    private final Map<Heads, Changed> changed = new LinkedHashMap<>(HEADS_KEPT, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Heads, Changed> eldest) {
            return size() > HEADS_KEPT;
        }
    };

    DraftLines(GitObjects git, DiffSource diffs) {
        this.git = git;
        this.diffs = diffs;
    }

    /** The text files the PR changed, by side: their paths at the head and at the merge-base. */
    record Changed(Set<RepoPath> head, Set<RepoPath> base, Set<RepoPath> binary) {}

    /** What a check found. */
    sealed interface Check {
        /** The lines are there. {@code quotedSha256} hashes them joined with {@code \n}. */
        record Located(String quotedSha256) implements Check {}

        /** Why a comment can't sit there, for the user. */
        record Refused(String reason) implements Check {}
    }

    /** Checks at {@code heads}, reading each file once. */
    Reads at(Heads heads) {
        return new Reads(heads, changed(heads));
    }

    private Changed changed(Heads heads) {
        synchronized (changed) {
            Changed known = changed.get(heads);
            if (known != null) {
                return known;
            }
        }
        // git runs outside the lock: two first calls may both run it, which is harmless
        PrDiff diff = diffs.diff(heads.mergeBase(), heads.head());
        Set<RepoPath> head = new HashSet<>();
        Set<RepoPath> base = new HashSet<>();
        Set<RepoPath> binary = new HashSet<>();
        for (FileDiff file : diff.files()) {
            if (file.binary()) {
                file.headPath().ifPresent(binary::add);
                file.basePath().ifPresent(binary::add);
            } else {
                file.headPath().ifPresent(head::add);
                file.basePath().ifPresent(base::add);
            }
        }
        Changed found = new Changed(Set.copyOf(head), Set.copyOf(base), Set.copyOf(binary));
        synchronized (changed) {
            changed.put(heads, found);
        }
        return found;
    }

    /** The checks of one call. */
    final class Reads {
        private final Heads heads;
        private final Changed files;
        private final Map<String, Optional<List<String>>> read = new HashMap<>();

        private Reads(Heads heads, Changed files) {
            this.heads = heads;
            this.files = files;
        }

        Check check(RepoPath path, Side side, LineRange lines) {
            if (files.binary().contains(path)) {
                return new Check.Refused(path + " is a binary file");
            }
            Set<RepoPath> onSide = side == Side.HEAD ? files.head() : files.base();
            if (!onSide.contains(path)) {
                return new Check.Refused(path + " is not a file the PR changed on the " + side + " side");
            }
            CommitSha commit = side == Side.HEAD ? heads.head() : heads.mergeBase();
            Optional<List<String>> text = read.computeIfAbsent(
                    commit.hex() + ":" + path.value(),
                    unused -> git.blob(commit, path).map(DraftLines::lines));
            if (text.isEmpty()) {
                return new Check.Refused(path + " can't be read at " + commit.shortHex());
            }
            if (lines.end() > text.get().size()) {
                return new Check.Refused("lines " + lines + " are outside " + path + ", which has "
                        + text.get().size() + " lines");
            }
            return new Check.Located(sha256(String.join("\n", text.get().subList(lines.start() - 1, lines.end()))));
        }
    }

    /** The file's lines as an anchor counts them: a final newline ends the last line. */
    static List<String> lines(byte[] blob) {
        String content = new String(blob, StandardCharsets.UTF_8);
        if (content.isEmpty()) {
            return List.of();
        }
        List<String> lines = List.of(content.split("\n", -1));
        return content.endsWith("\n") ? lines.subList(0, lines.size() - 1) : lines;
    }

    static String sha256(String text) {
        return sha256(text.getBytes(StandardCharsets.UTF_8));
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
