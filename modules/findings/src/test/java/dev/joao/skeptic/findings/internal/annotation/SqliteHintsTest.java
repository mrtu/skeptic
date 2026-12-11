package dev.joao.skeptic.findings.internal.annotation;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.annotation.HintAnnotations.HintAnchor;
import dev.joao.skeptic.findings.annotation.HintAnnotations.StoredHint;
import dev.joao.skeptic.findings.internal.AnchorRows;
import dev.joao.skeptic.store.TestDatabase;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;

class SqliteHintsTest {

    static final String HEAD_1 = "1".repeat(40);
    static final String HEAD_2 = "2".repeat(40);

    private final TestDatabase db = TestDatabase.create(FindingsModule.SCHEMA);
    private final JdbcClient jdbc = JdbcClient.create(db.dataSource());
    private final SqliteHints hints = new SqliteHints(db.dataSource());

    @BeforeEach
    void jobs() {
        // The jobs module's table, as much of it as the read needs
        jdbc.sql("CREATE TABLE job (id TEXT PRIMARY KEY, type TEXT NOT NULL, pr_number INTEGER, head_sha TEXT)")
                .update();
    }

    @AfterEach
    void close() {
        db.close();
    }

    private void job(String id, String type, int pr, String head) {
        jdbc.sql("INSERT INTO job (id, type, pr_number, head_sha) VALUES (?, ?, ?, ?)")
                .params(id, type, pr, head)
                .update();
    }

    private void hint(String id, String job, String kind, String state, Optional<AnchorInput> anchor) {
        jdbc.sql("INSERT INTO hint (id, job_id, unit, anchor_json, kind, text, state) VALUES (?, ?, NULL, ?, ?, ?, ?)")
                .params(id, job, anchor.map(AnchorInput::toString).orElse(null), kind, "text " + id, state)
                .update();
    }

    private static AnchorInput input(String path, int start, int end, String quoted) {
        return new AnchorInput(Side.HEAD, RepoPath.of(path), LineRange.of(start, end), quoted, AnchorRole.PRIMARY);
    }

    @Test
    void readsTheActiveHintsOfTheNewestReviewThatLeftAnyInOrder() {
        job("01JF0000000000000000000JA1", "REVIEW", 7, HEAD_1);
        job("01JF0000000000000000000JA2", "REVIEW", 7, HEAD_2);
        job("01JF0000000000000000000JA3", "REVIEW", 7, HEAD_2);
        job("01JF0000000000000000000JA4", "EXPLAIN", 7, HEAD_2);
        job("01JF0000000000000000000JA5", "REVIEW", 8, HEAD_2);
        hint("01JF0000000000000000000H01", "01JF0000000000000000000JA1", "RISK", "ACTIVE", Optional.empty());
        hint("01JF0000000000000000000H03", "01JF0000000000000000000JA2", "RISK", "ACTIVE", Optional.empty());
        hint(
                "01JF0000000000000000000H02",
                "01JF0000000000000000000JA2",
                "INTENT",
                "ACTIVE",
                Optional.of(input("a/B.java", 3, 4, "x")));
        hint("01JF0000000000000000000H04", "01JF0000000000000000000JA2", "RISK", "DISMISSED", Optional.empty());
        hint("01JF0000000000000000000H05", "01JF0000000000000000000JA3", "RISK", "DISMISSED", Optional.empty());
        hint("01JF0000000000000000000H06", "01JF0000000000000000000JA4", "FIX", "ACTIVE", Optional.empty());
        hint("01JF0000000000000000000H07", "01JF0000000000000000000JA5", "RISK", "ACTIVE", Optional.empty());

        List<StoredHint> read = hints.hints(PrNumber.of(7));

        assertThat(read)
                .extracting(StoredHint::id)
                .as("JA3 left no active hint, the explain job is not a review, PR 8 is another PR")
                .containsExactly("01JF0000000000000000000H02", "01JF0000000000000000000H03");
        StoredHint first = read.getFirst();
        assertThat(first.head().hex()).isEqualTo(HEAD_2);
        assertThat(first.job().value()).isEqualTo("01JF0000000000000000000JA2");
        assertThat(first.kind()).isEqualTo("INTENT");
        assertThat(first.anchor())
                .contains(
                        new HintAnchor(Side.HEAD, RepoPath.of("a/B.java"), LineRange.of(3, 4), AnchorRows.sha256("x")));
        assertThat(hints.hints(PrNumber.of(9))).isEmpty();
    }

    @Test
    void theVersionChangesWithEveryHintAndState() {
        job("01JF0000000000000000000JA1", "REVIEW", 7, HEAD_1);
        String none = hints.version(PrNumber.of(7));
        hint("01JF0000000000000000000H01", "01JF0000000000000000000JA1", "RISK", "ACTIVE", Optional.empty());
        String one = hints.version(PrNumber.of(7));
        jdbc.sql("UPDATE hint SET state = 'DISMISSED'").update();
        String dismissed = hints.version(PrNumber.of(7));

        assertThat(List.of(none, one, dismissed)).doesNotHaveDuplicates();
    }

    @Test
    void anAnchorIsReadBackFromItsStoredTextFormWhateverItsQuotedTextHolds() {
        String quoted = "if (a, lines=3, quotedText=b) {\n  x, role=PRIMARY]\n}";
        Optional<HintAnchor> anchor =
                SqliteHints.anchor(input("dir with space/C.java", 7, 7, quoted).toString());

        assertThat(anchor)
                .contains(new HintAnchor(
                        Side.HEAD, RepoPath.of("dir with space/C.java"), LineRange.line(7), AnchorRows.sha256(quoted)));
        assertThat(SqliteHints.anchor(
                        new AnchorInput(Side.BASE, RepoPath.of("a.txt"), LineRange.of(1, 2), "", AnchorRole.RELATED)
                                .toString()))
                .map(HintAnchor::side)
                .contains(Side.BASE);
    }

    @Test
    void storedTextThatIsNoAnchorReadsAsNone() {
        assertThat(SqliteHints.anchor("{\"side\":\"HEAD\"}")).isEmpty();
        assertThat(SqliteHints.anchor("AnchorInput[side=HEAD, path=a.txt, lines=0, quotedText=x, role=PRIMARY]"))
                .as("line 0")
                .isEmpty();
        assertThat(SqliteHints.anchor("AnchorInput[side=HEAD, path=../a.txt, lines=1, quotedText=x, role=PRIMARY]"))
                .as("a path out of the repository")
                .isEmpty();
        assertThat(SqliteHints.anchor("AnchorInput[side=HEAD, path=a.txt, lines=5-2, quotedText=x, role=PRIMARY]"))
                .isEmpty();
    }
}
