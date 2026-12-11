package dev.joao.skeptic.findings.export;

import static dev.joao.skeptic.findings.export.ExportFixture.PR;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.edits.EditOutcome;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.internal.AnchorRows;
import dev.joao.skeptic.findings.internal.export.ExporterImpl;
import dev.joao.skeptic.findings.internal.export.PrLocks;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Helpers for proposals over the PR 301 store of {@link ExportFixture}, with a reopen probe of the test's choice. */
final class ProposalFixture {
    static final String WHY = "The filter checks the org on every path that reaches save.";

    final ExportFixture f;
    final PendingEdits edits;
    final JobId job;

    ProposalFixture(ExportFixture f, ReopenProbe reopen) {
        this.f = f;
        this.edits = FindingsModule.pendingEdits(f.db.dataSource(), f.git, f.ids, f.clock, reopen);
        this.job = f.job();
    }

    Exporter exporter(ExportLint lint, ReopenProbe reopen) {
        return new ExporterImpl(
                f.jdbc(),
                new TransactionTemplate(new DataSourceTransactionManager(f.db.dataSource())),
                edits,
                lint,
                FindingsModule.promoter(),
                f.clock,
                new PrLocks(),
                reopen);
    }

    static EditPayload.Text title(String title) {
        return new EditPayload.Text(
                Optional.of(title), Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty());
    }

    static EditPayload.Text what(String what) {
        return new EditPayload.Text(
                Optional.empty(), Optional.empty(), Optional.of(what), Optional.empty(), Optional.empty());
    }

    /** An anchor of the fixture's cache file at its head. */
    Anchor anchor(int start, int end, AnchorRole role) {
        StringBuilder quoted = new StringBuilder();
        for (int i = start; i <= end; i++) {
            quoted.append(i == start ? "" : "\n").append("line").append(i);
        }
        return new Anchor(
                f.head(),
                ExportFixture.CACHE,
                Side.HEAD,
                LineRange.of(start, end),
                AnchorRows.sha256(quoted.toString()),
                role,
                false);
    }

    PendingEdit propose(FindingKey finding, EditPayload payload) {
        return ExportFixture.recorded(edits.propose(finding, payload, WHY, job, Optional.empty()));
    }

    PendingEdit propose(JobId other, FindingKey finding, EditPayload payload) {
        return ExportFixture.recorded(edits.propose(finding, payload, WHY, other, Optional.empty()));
    }

    static List<String> refused(EditOutcome outcome) {
        if (outcome instanceof EditOutcome.Refused r) {
            return r.reasons();
        }
        throw new AssertionError("recorded: " + outcome);
    }

    String state(PendingEdit edit) {
        return column(edit, "state");
    }

    String column(PendingEdit edit, String column) {
        return f.jdbc()
                .sql("SELECT " + column + " FROM pending_edit WHERE id = ?")
                .param(edit.id().value())
                .query((rs, row) -> Optional.ofNullable(rs.getString(1)).orElse(""))
                .single();
    }

    /** Merges {@code text} as the review file of a review that submitted nothing. */
    void merge(String text) {
        var view = ReviewFileParser.create()
                .parse(text.getBytes(StandardCharsets.UTF_8))
                .file()
                .orElseThrow()
                .buildView();
        FindingsModule.merger(f.db.dataSource(), f.ids).mergeAndPersist(PR, view, f.job());
    }

    /** Writes {@code text} as the review file on disk. */
    void write(String text) {
        try {
            Files.writeString(f.reviewFile, text);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * A fixed finding {@code 301-W5} the store has and the file names nowhere, with the text Skeptic kept of it when
     * {@code withText}.
     */
    FindingKey closedFinding(boolean withText) {
        FindingKey key = FindingKey.of(f.ids.next());
        dev.joao.skeptic.findings.testing.History.seed(
                f.db.dataSource(),
                rows -> rows.sql("""
                        INSERT INTO finding (key, pr_number, file_id, letter, current_severity, title, origin, status,
                            file_text_json, file_block_hash)
                        VALUES (?, 301, '301-W5', 'W', 'WARNING', 'Settings are read twice', 'FILE_ONLY', 'FIXED', ?, ?)
                        """)
                        .param(key.value())
                        .param(withText ? TEXT : null)
                        .param(withText ? AnchorRows.sha256(TEXT) : null)
                        .update());
        return key;
    }

    private static final String TEXT = """
            {"title":"Settings are read twice","where":"SettingsCache.java:5-6","what":"The loader reads twice.",\
            "failure":"Every request pays for two reads.","rule":"Performance - one read","raised":"2026-03-01"}""";

    /** Gives the finding a primary anchor on the fixture's cache file. */
    void anchor(FindingKey finding) {
        dev.joao.skeptic.findings.testing.History.seed(
                f.db.dataSource(),
                rows -> AnchorRows.replaceAnchors(
                        rows,
                        finding,
                        List.of(new AnchorRows.Stored(anchor(30, 30, AnchorRole.PRIMARY), Optional.empty()))));
    }

    /** The fixture's file with 301-S1 voided by the reviewer, as an export would leave it, merged. */
    void voidS1() {
        ExportFixture.recorded(edits.voidFinding(f.key("301-S1"), "Strings are fine here", "joao"));
        ExportResult done =
                f.exporter(new DocumentedRulesLint()).export(ExportRequest.humanPass(PR, f.reviewFile, f.job()));
        if (!(done instanceof ExportResult.Exported)) {
            throw new AssertionError("not exported: " + done);
        }
    }
}
