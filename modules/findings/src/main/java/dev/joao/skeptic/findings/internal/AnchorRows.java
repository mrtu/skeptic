package dev.joao.skeptic.findings.internal;

import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.FlowStep;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.anchors.AnchorStatus;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Writes a submission's anchors and flow onto a finding, replacing what it had. Used by the sink for a live draft and
 * by the merger after promotion. Runs inside the caller's transaction and reads no git: a submission's quoted text was
 * checked to equal the text at its anchor, so its hash is the hash of that text.
 */
public final class AnchorRows {
    private AnchorRows() {}

    /**
     * An anchor as stored, with what a re-review did to it.
     *
     * @param status empty for an anchor as stated or derived at its own head, else mapped, moved or lost
     */
    public record Stored(Anchor anchor, Optional<AnchorStatus> status) {}

    /**
     * Replaces a finding's anchors and flow with a submission's.
     *
     * @param head the commit {@code HEAD} anchors were checked at
     * @param mergeBase the commit {@code BASE} anchors were checked at
     */
    public static void replace(
            JdbcClient jdbc, FindingKey key, FindingSubmission s, CommitSha head, CommitSha mergeBase) {
        jdbc.sql("DELETE FROM finding_anchor WHERE finding_key = ?")
                .param(key.value())
                .update();
        jdbc.sql("DELETE FROM finding_flow WHERE finding_key = ?")
                .param(key.value())
                .update();
        int pos = 0;
        for (AnchorInput a : s.anchors()) {
            CommitSha commit = a.side() == Side.HEAD ? head : mergeBase;
            jdbc.sql("""
                            INSERT INTO finding_anchor (finding_key, position, commit_sha, path, side, line_start,
                                line_end, quoted_sha256, role, derived)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            """)
                    .params(
                            key.value(),
                            pos++,
                            commit.hex(),
                            a.path().value(),
                            a.side().name(),
                            a.lines().start(),
                            a.lines().end(),
                            sha256(a.quotedText()),
                            a.role().name(),
                            false)
                    .update();
        }
        pos = 0;
        for (FlowStep step : s.flow()) {
            jdbc.sql("""
                            INSERT INTO finding_flow (finding_key, position, symbol_id, path, line, note, computed)
                            VALUES (?, ?, ?, ?, ?, ?, ?)
                            """)
                    .param(key.value())
                    .param(pos++)
                    .param(step.symbol().isPresent() ? step.symbol().get().value() : null)
                    .param(step.path().isPresent() ? step.path().get().value() : null)
                    .param(step.line().isPresent() ? step.line().getAsInt() : null)
                    .param(step.note())
                    .param(step.computed())
                    .update();
        }
    }

    /**
     * Replaces a finding's anchors with ones Skeptic placed (derived from {@code Where}, carried to a new head) or the
     * user stated, keeping each one's commit, derived flag and status. Leaves the flow alone.
     */
    public static void replaceAnchors(JdbcClient jdbc, FindingKey key, List<Stored> anchors) {
        jdbc.sql("DELETE FROM finding_anchor WHERE finding_key = ?")
                .param(key.value())
                .update();
        int pos = 0;
        for (Stored stored : anchors) {
            Anchor a = stored.anchor();
            jdbc.sql("""
                            INSERT INTO finding_anchor (finding_key, position, commit_sha, path, side, line_start,
                                line_end, quoted_sha256, role, derived, status)
                            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                            """)
                    .param(key.value())
                    .param(pos++)
                    .param(a.commit().hex())
                    .param(a.path().value())
                    .param(a.side().name())
                    .param(a.lines().start())
                    .param(a.lines().end())
                    .param(a.quotedSha256())
                    .param(a.role().name())
                    .param(a.derived())
                    .param(stored.status().map(AnchorStatus::name).orElse(null))
                    .update();
        }
    }

    /** A finding's anchors as stored, in order. */
    public static List<Stored> read(JdbcClient jdbc, FindingKey key) {
        return jdbc.sql("""
                        SELECT commit_sha, path, side, line_start, line_end, quoted_sha256, role, derived, status
                        FROM finding_anchor WHERE finding_key = ? ORDER BY position
                        """)
                .param(key.value())
                .query((rs, row) -> new Stored(
                        new Anchor(
                                CommitSha.of(rs.getString("commit_sha")),
                                dev.joao.skeptic.core.model.RepoPath.of(rs.getString("path")),
                                Side.valueOf(rs.getString("side")),
                                dev.joao.skeptic.core.model.LineRange.of(
                                        rs.getInt("line_start"), rs.getInt("line_end")),
                                rs.getString("quoted_sha256"),
                                dev.joao.skeptic.core.model.AnchorRole.valueOf(rs.getString("role")),
                                rs.getBoolean("derived")),
                        Optional.ofNullable(rs.getString("status")).map(AnchorStatus::valueOf)))
                .list();
    }

    /** What a re-review did to each of a finding's anchors, in anchor order. Empty for one as stated. */
    public static List<Optional<AnchorStatus>> statuses(JdbcClient jdbc, FindingKey key) {
        return jdbc.sql("SELECT status FROM finding_anchor WHERE finding_key = ? ORDER BY position")
                .param(key.value())
                .query((rs, row) -> Optional.ofNullable(rs.getString("status")).map(AnchorStatus::valueOf))
                .list();
    }

    /** The SHA-256 of the text, in lowercase hex, as anchors store quoted text. */
    public static String sha256(String text) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
