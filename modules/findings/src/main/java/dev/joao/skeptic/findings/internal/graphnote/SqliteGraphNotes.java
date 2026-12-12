package dev.joao.skeptic.findings.internal.graphnote;

import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.graphnote.GraphNotes;
import dev.joao.skeptic.findings.internal.events.EventScopes;
import dev.joao.skeptic.findings.internal.events.EventSpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The {@code graph_note} table of {@code V16__graph_note.sql}. One {@code INSERT ... SELECT} stores a note only when
 * it is no repeat, the job is under its cap and has written on no other PR and as no other kind of run, so two calls
 * at once can never pass the cap between them. When it stores nothing, the same transaction says why.
 */
public final class SqliteGraphNotes implements GraphNotes {

    /** The most notes read for one PR: the newest are kept. */
    public static final int LIMIT = 1_000;

    private final JdbcClient jdbc;
    private final TransactionTemplate tx;
    private final EventScopes events;
    private final UlidGenerator ids;
    private final Clock clock;

    public SqliteGraphNotes(DataSource dataSource, UlidGenerator ids, Clock clock) {
        this.jdbc = JdbcClient.create(dataSource);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        this.events = new EventScopes(jdbc, ids);
        this.ids = ids;
        this.clock = clock;
    }

    @Override
    public Added add(NewNote note) {
        String text = clean(note.text());
        int length = text.codePointCount(0, text.length());
        if (text.isEmpty()) {
            return new Added.Refused("the note's text is blank once control and format characters are removed");
        }
        if (length > TEXT_MAX) {
            return new Added.Refused("the note's text is " + length + " characters, more than " + TEXT_MAX);
        }
        if (note.side() == Side.HEAD && !note.commit().equals(note.head())) {
            return new Added.Refused("a HEAD note is checked at the head the job pinned");
        }
        String dedup = dedup(note, text);
        Added added = tx.execute(status -> events.within(spec(note), scope -> insert(note, text, dedup)));
        return java.util.Objects.requireNonNull(added);
    }

    private static EventSpec spec(NewNote note) {
        Actor actor = switch (note.run()) {
            case REVIEW -> Actor.reviewJob(note.job());
            case ASK -> Actor.askJob(note.job());
            case EXPLAIN -> Actor.system();
        };
        return EventSpec.of(actor, EventOperation.CREATED)
                .head(note.head())
                .reason("graph note of " + note.run().name().toLowerCase(java.util.Locale.ROOT) + " job "
                        + note.job().value());
    }

    private Added insert(NewNote note, String text, String dedup) {
        String id = ids.next();
        Instant at = clock.instant();
        Optional<Edge> edge = note.edge();
        int stored = jdbc.sql("""
                        INSERT INTO graph_note (id, pr_number, job_id, run_kind, head_sha, commit_sha, side, symbol,
                            callee, edge_kind, confidence, site_path, site_line, note, text, dedup, created_at)
                        SELECT ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?
                        WHERE NOT EXISTS (
                                SELECT 1 FROM graph_note WHERE pr_number = ? AND commit_sha = ? AND dedup = ?)
                            AND NOT EXISTS (
                                SELECT 1 FROM graph_note WHERE job_id = ? AND (pr_number <> ? OR run_kind <> ?))
                            AND (SELECT COUNT(*) FROM graph_note WHERE job_id = ?) < ?
                        """)
                .param(id)
                .param(note.pr().value())
                .param(note.job().value())
                .param(note.run().name())
                .param(note.head().hex())
                .param(note.commit().hex())
                .param(note.side().name())
                .param(note.symbol().value())
                .param(edge.map(e -> e.callee().value()).orElse(null))
                .param(edge.map(e -> e.kind().name()).orElse(null))
                .param(edge.map(e -> e.confidence().name()).orElse(null))
                .param(edge.flatMap(Edge::site).map(s -> s.path().value()).orElse(null))
                .param(edge.flatMap(Edge::site).map(Site::line).orElse(null))
                .param(note.note().name())
                .param(text)
                .param(dedup)
                .param(at.toString())
                .param(note.pr().value())
                .param(note.commit().hex())
                .param(dedup)
                .param(note.job().value())
                .param(note.pr().value())
                .param(note.run().name())
                .param(note.job().value())
                .param(note.run().cap())
                .update();
        if (stored == 1) {
            return new Added.Stored(new StoredNote(
                    id,
                    note.pr(),
                    note.job(),
                    note.run(),
                    note.head(),
                    note.commit(),
                    note.side(),
                    note.symbol(),
                    edge,
                    note.note(),
                    text,
                    at));
        }
        Optional<String> existing = jdbc.sql(
                        "SELECT id FROM graph_note WHERE pr_number = ? AND commit_sha = ? AND dedup = ?")
                .param(note.pr().value())
                .param(note.commit().hex())
                .param(dedup)
                .query(String.class)
                .optional();
        if (existing.isPresent()) {
            return new Added.Duplicate(existing.get());
        }
        boolean elsewhere =
                jdbc.sql("SELECT COUNT(*) FROM graph_note WHERE job_id = ? AND (pr_number <> ? OR run_kind <> ?)")
                                .param(note.job().value())
                                .param(note.pr().value())
                                .param(note.run().name())
                                .query(Integer.class)
                                .single()
                        > 0;
        if (elsewhere) {
            return new Added.Refused("this job wrote its notes on another PR or as another kind of run");
        }
        return new Added.Capped(note.run().cap());
    }

    @Override
    public List<StoredNote> notes(PrNumber pr) {
        return jdbc.sql("""
                        SELECT * FROM (SELECT * FROM graph_note WHERE pr_number = ? ORDER BY id DESC LIMIT ?)
                        ORDER BY id
                        """).param(pr.value()).param(LIMIT).query(SqliteGraphNotes::map).list().stream()
                .flatMap(Optional::stream)
                .toList();
    }

    @Override
    public int count(JobId job) {
        return jdbc.sql("SELECT COUNT(*) FROM graph_note WHERE job_id = ?")
                .param(job.value())
                .query(Integer.class)
                .single();
    }

    @Override
    public String version(PrNumber pr) {
        return jdbc.sql("SELECT COALESCE(MAX(id), '') || ':' || COUNT(*) FROM graph_note WHERE pr_number = ?")
                .param(pr.value())
                .query(String.class)
                .single();
    }

    /** A row read back, empty when it holds what the model refuses (it cannot, by the table's checks). */
    private static Optional<StoredNote> map(ResultSet rs, int row) throws SQLException {
        try {
            Optional<Edge> edge = Optional.empty();
            String callee = rs.getString("callee");
            if (callee != null) {
                String sitePath = rs.getString("site_path");
                int siteLine = rs.getInt("site_line");
                Optional<Site> site =
                        sitePath == null ? Optional.empty() : Optional.of(new Site(RepoPath.of(sitePath), siteLine));
                edge = Optional.of(new Edge(
                        SymbolId.of(callee),
                        ReferenceKind.valueOf(rs.getString("edge_kind")),
                        Confidence.valueOf(rs.getString("confidence")),
                        site));
            }
            return Optional.of(new StoredNote(
                    rs.getString("id"),
                    PrNumber.of(rs.getInt("pr_number")),
                    JobId.of(rs.getString("job_id")),
                    RunKind.valueOf(rs.getString("run_kind")),
                    CommitSha.of(rs.getString("head_sha")),
                    CommitSha.of(rs.getString("commit_sha")),
                    Side.valueOf(rs.getString("side")),
                    SymbolId.of(rs.getString("symbol")),
                    edge,
                    NoteType.valueOf(rs.getString("note")),
                    rs.getString("text"),
                    Instant.parse(rs.getString("created_at"))));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /**
     * Untrusted text as a note keeps it: one line, without control, format (bidi, zero-width), separator, private use,
     * unassigned or lone surrogate characters, white space runs made one space, stripped.
     */
    public static String clean(String raw) {
        StringBuilder out = new StringBuilder(raw.length());
        raw.codePoints().forEach(cp -> {
            if (Character.isWhitespace(cp) || Character.isSpaceChar(cp)) {
                out.append(' ');
                return;
            }
            int type = Character.getType(cp);
            if (type == Character.CONTROL
                    || type == Character.FORMAT
                    || type == Character.LINE_SEPARATOR
                    || type == Character.PARAGRAPH_SEPARATOR
                    || type == Character.SURROGATE
                    || type == Character.PRIVATE_USE
                    || type == Character.UNASSIGNED) {
                return;
            }
            out.appendCodePoint(cp);
        });
        return out.toString().replaceAll(" {2,}", " ").strip();
    }

    /** The SHA-256 of what makes two notes the same: side, symbol, callee, site line and text. */
    static String dedup(NewNote note, String text) {
        StringBuilder key = new StringBuilder()
                .append(note.side().name())
                .append('\u0000')
                .append(note.symbol().value())
                .append('\u0000');
        note.edge().ifPresent(e -> {
            key.append(e.callee().value()).append('\u0000');
            e.site().ifPresent(s -> key.append(s.line()));
        });
        key.append('\u0000').append(text);
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(sha.digest(key.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is missing", e);
        }
    }
}
