package dev.joao.skeptic.findings.internal;

import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.FlowStep;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.Side;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Writes a submission's anchors and flow onto a finding, replacing what it had. Used by the sink for a live draft and
 * by the merger after promotion. Runs inside the caller's transaction and reads no git: a submission's quoted text was
 * checked to equal the text at its anchor, so its hash is the hash of that text.
 */
final class AnchorRows {
    private AnchorRows() {}

    /**
     * @param head the commit {@code HEAD} anchors were checked at
     * @param mergeBase the commit {@code BASE} anchors were checked at
     */
    static void replace(JdbcClient jdbc, FindingKey key, FindingSubmission s, CommitSha head, CommitSha mergeBase) {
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

    static String sha256(String text) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
