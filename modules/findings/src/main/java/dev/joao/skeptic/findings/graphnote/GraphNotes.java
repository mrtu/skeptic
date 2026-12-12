package dev.joao.skeptic.findings.graphnote;

import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.Checks;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.findings.internal.graphnote.SqliteGraphNotes;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;

/**
 * Graph notes ({@code docs/design/code-refs-and-annotations.md} §4): an agent's note on a method or a call, a
 * condition, a guard or an effect a reader needs while following the flow. Written by {@code submit_graph_note} in
 * review, ask and explain runs, after the tool checked the target against the code index. Append-only.
 *
 * <p>The store is the last line: whatever its caller checked, it refuses text past {@value #TEXT_MAX} code points or
 * blank once cleaned, a run's note past its kind's cap, a job writing on a second PR or as a second kind of run, and
 * keeps one note per PR, commit, side, target and text (a repeat answers {@link Added.Duplicate}). Text is kept as
 * data: one line, control, format (bidi, zero-width), separator and private use characters removed.
 */
public interface GraphNotes {

    /** The most code points of a note's text. */
    int TEXT_MAX = 300;

    /** The kind of run that wrote a note, with the most notes one run may store (Decisions, Q4). */
    enum RunKind {
        /** A full review: at most 30. */
        REVIEW(30),
        /** An agent's turn on one finding: at most 10. */
        ASK(10),
        /** An explanation of the PR's flows: at most 200. */
        EXPLAIN(200);

        private final int cap;

        RunKind(int cap) {
            this.cap = cap;
        }

        /** The most notes one run of this kind may store. */
        public int cap() {
            return cap;
        }
    }

    /** What a note says, the annotation's {@code GraphNote.note}. */
    enum NoteType {
        CONDITION,
        GUARD,
        EFFECT,
        NOTE
    }

    /** A call site: the caller's file and the line of the call. */
    record Site(RepoPath path, int line) {
        public Site {
            Checks.require(line >= 1 && line <= 10_000_000, "a site line is 1 to 10,000,000");
        }
    }

    /**
     * The call of a note on a call: {@code symbol} (the caller) calls {@code callee}, as the index has the edge.
     *
     * @param kind how the index has the edge: a call, a method reference and so on
     * @param confidence how sure the index is of it, kept as the index had it
     * @param site where the call is, when known
     */
    record Edge(SymbolId callee, ReferenceKind kind, Confidence confidence, Optional<Site> site) {}

    /**
     * A note to store.
     *
     * @param head the PR head the job pinned
     * @param commit the commit the target was checked at: {@code head} for HEAD, the merge-base for BASE
     * @param symbol the method, or the caller of a call
     * @param edge present for a note on a call
     * @param text untrusted, as the agent gave it
     */
    record NewNote(
            PrNumber pr,
            JobId job,
            RunKind run,
            CommitSha head,
            CommitSha commit,
            Side side,
            SymbolId symbol,
            Optional<Edge> edge,
            NoteType note,
            String text) {}

    /**
     * A stored note.
     *
     * @param text untrusted, one line, at most {@value #TEXT_MAX} code points
     */
    record StoredNote(
            String id,
            PrNumber pr,
            JobId job,
            RunKind run,
            CommitSha head,
            CommitSha commit,
            Side side,
            SymbolId symbol,
            Optional<Edge> edge,
            NoteType note,
            String text,
            Instant at) {}

    /** What {@link #add} did. */
    sealed interface Added {
        /** Stored. */
        record Stored(StoredNote note) implements Added {}

        /** The PR has this note at this commit already: nothing stored, and no slot taken. */
        record Duplicate(String id) implements Added {}

        /** The run stored as many notes as its kind may. */
        record Capped(int max) implements Added {}

        /** Refused, with Skeptic's reason: never the agent's text. */
        record Refused(String reason) implements Added {}
    }

    /** Stores a note, in one transaction, unless it is a repeat, past the run's cap or refused. */
    Added add(NewNote note);

    /** The PR's notes, oldest first, at most {@value SqliteGraphNotes#LIMIT}: the newest kept when there are more. */
    List<StoredNote> notes(PrNumber pr);

    /** How many notes the job stored. */
    int count(JobId job);

    /** A token that changes whenever {@link #notes} may. */
    String version(PrNumber pr);

    /** The text as the store keeps it: one line, cleaned, stripped. May be blank, which {@link #add} refuses. */
    static String clean(String raw) {
        return SqliteGraphNotes.clean(raw);
    }

    /** Over the {@code graph_note} table of {@code skeptic.db} (V16). */
    static GraphNotes sqlite(DataSource dataSource, UlidGenerator ids, Clock clock) {
        return new SqliteGraphNotes(dataSource, ids, clock);
    }
}
