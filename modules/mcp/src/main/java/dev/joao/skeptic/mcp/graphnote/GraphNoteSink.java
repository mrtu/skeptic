package dev.joao.skeptic.mcp.graphnote;

import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Where {@code submit_graph_note} stores a note once it checked the target against the code index (REF-4,
 * {@code docs/design/code-refs-and-annotations.md} §4). The app's implementation is the findings module's
 * {@code GraphNotes} store, which enforces the caps and the de-duplication itself: whatever a handler checks, the
 * store is the last line.
 */
public interface GraphNoteSink {

    /** The kind of run that writes, with the most notes one run of it may store (Decisions, Q4). */
    enum Run {
        REVIEW(30),
        ASK(10),
        EXPLAIN(200);

        private final int cap;

        Run(int cap) {
            this.cap = cap;
        }

        public int cap() {
            return cap;
        }
    }

    /** What a note says. */
    enum NoteType {
        CONDITION,
        GUARD,
        EFFECT,
        NOTE
    }

    /** A call site: the caller's file and the call's line. */
    record Site(RepoPath path, int line) {}

    /**
     * The call a note sits on, as the index has it.
     *
     * @param kind a call, a method reference and so on
     * @param confidence kept as the index had it
     */
    record Call(SymbolId callee, ReferenceKind kind, Confidence confidence, Optional<Site> site) {}

    /**
     * A checked note. Every field but {@code text} comes from the job's scope or the code index, never from the
     * agent's arguments as given.
     *
     * @param head the PR head the job pinned
     * @param commit the commit the target was checked at: {@code head} for HEAD, the merge-base for BASE
     * @param symbol the method, or the caller of the call
     * @param text untrusted
     */
    record Note(
            JobId job,
            PrNumber pr,
            Run run,
            CommitSha head,
            CommitSha commit,
            Side side,
            SymbolId symbol,
            Optional<Call> call,
            NoteType note,
            String text) {}

    /** What the store did. */
    sealed interface Result {
        record Stored(String id) implements Result {}

        record Duplicate(String id) implements Result {}

        record Capped(int max) implements Result {}

        /** Skeptic's reason, never the agent's text. */
        record Refused(String reason) implements Result {}
    }

    Result add(Note note);

    /**
     * A sink in memory with the store's caps and de-duplication (per PR, commit, side, target and text), for tests.
     * Thread-safe. {@link InMemory#notes()} lists what it kept.
     */
    static InMemory inMemory() {
        return new InMemory();
    }

    /** The sink of {@link #inMemory()}. */
    final class InMemory implements GraphNoteSink {
        private final List<Note> kept = new ArrayList<>();
        private final Map<String, String> ids = new HashMap<>();

        private InMemory() {}

        @Override
        public synchronized Result add(Note note) {
            String text = note.text().strip().replaceAll("\\s+", " ");
            if (text.isEmpty() || text.codePointCount(0, text.length()) > 300) {
                return new Result.Refused("the text is blank or longer than 300 characters");
            }
            String key = note.pr().value() + "|" + note.commit().hex() + "|" + note.side() + "|"
                    + note.symbol().value() + "|"
                    + note.call()
                            .map(c -> c.callee().value() + "|"
                                    + c.site().map(s -> s.line()).orElse(0))
                            .orElse("") + "|" + text;
            String existing = ids.get(key);
            if (existing != null) {
                return new Result.Duplicate(existing);
            }
            boolean elsewhere = kept.stream()
                    .anyMatch(n -> n.job().equals(note.job()) && (!n.pr().equals(note.pr()) || n.run() != note.run()));
            if (elsewhere) {
                return new Result.Refused("this job wrote its notes on another PR or as another kind of run");
            }
            long count = kept.stream().filter(n -> n.job().equals(note.job())).count();
            if (count >= note.run().cap()) {
                return new Result.Capped(note.run().cap());
            }
            String id = "N" + (kept.size() + 1);
            kept.add(note);
            ids.put(key, id);
            return new Result.Stored(id);
        }

        /** The notes kept, in the order they came. */
        public synchronized List<Note> notes() {
            return List.copyOf(kept);
        }
    }
}
