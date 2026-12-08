package dev.joao.skeptic.reviewfile.edit;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.reviewfile.Block;
import dev.joao.skeptic.reviewfile.ParseResult;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.reviewfile.ReviewFileWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/** Loads the synthetic edit fixtures and builds the inputs the tests share. */
final class EditFixtures {

    static final Path DIR =
            Path.of("../../fixtures/review-files/edit").toAbsolutePath().normalize();
    static final String PR_201 = "NO-ISSUE_pr_201_review.md";
    static final String PR_202 = "NO-ISSUE_pr_202_draft.md";
    static final String PR_203 = "NO-ISSUE_pr_203_compact.md";
    static final LocalDate SKILL = LocalDate.of(2026, 9, 9);
    static final LocalDate PASS_DATE = LocalDate.of(2026, 2, 10);
    static final CommitSha NEW_HEAD = CommitSha.of("abcdef0123456789abcdef0123456789abcdef01");
    static final CommitSha NEW_BASE = CommitSha.of("0123456789abcdef0123456789abcdef01234567");

    private EditFixtures() {}

    static String source(String name) {
        try {
            return Files.readString(DIR.resolve(name));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static ReviewFile load(String name) {
        return parse(source(name));
    }

    static ReviewFile parse(String text) {
        ParseResult result = ReviewFileParser.create().parse(text.getBytes(StandardCharsets.UTF_8));
        assertThat(result.problems()).isEmpty();
        return result.file().orElseThrow();
    }

    static String text(ReviewFile file) {
        return new String(ReviewFileWriter.create().write(file), StandardCharsets.UTF_8);
    }

    static FindingFileId id(String text) {
        return FindingFileId.parse(text).orElseThrow();
    }

    /** An Open row for every id that needs one, except those given in {@code overrides}. */
    static List<LogRow> rows(ReviewFile file, LogRow... overrides) {
        List<LogRow> rows = new ArrayList<>();
        for (FindingFileId id : ReviewFileEditor.idsNeedingRows(file)) {
            LogRow row = LogRow.of(id, Disposition.OPEN, "Still present, unchanged at the cited lines");
            for (LogRow override : overrides) {
                if (override.id().equals(id)) {
                    row = override;
                }
            }
            rows.add(row);
        }
        return rows;
    }

    static NewLogEntry entry(LogEntryKind kind, List<LogRow> rows) {
        return new NewLogEntry(
                PASS_DATE, kind, NEW_HEAD, SKILL, Verdict.REQUEST_CHANGES, "Second pass on the new head.", rows);
    }

    /** The edited file must parse back to the same blocks, so a later read sees what the editor built. */
    static void assertStable(ReviewFile edited) {
        assertThat(parse(text(edited)).blocks()).isEqualTo(edited.blocks());
    }

    /** The blocks of {@code after} that are not in {@code before}, matched in order (longest common subsequence). */
    static List<Block> added(ReviewFile before, ReviewFile after) {
        return unmatched(after.blocks(), before.blocks());
    }

    /** The blocks of {@code before} that are not in {@code after}. */
    static List<Block> removed(ReviewFile before, ReviewFile after) {
        return unmatched(before.blocks(), after.blocks());
    }

    private static List<Block> unmatched(List<Block> a, List<Block> b) {
        int[][] lcs = new int[a.size() + 1][b.size() + 1];
        for (int i = a.size() - 1; i >= 0; i--) {
            for (int j = b.size() - 1; j >= 0; j--) {
                lcs[i][j] = a.get(i).equals(b.get(j)) ? lcs[i + 1][j + 1] + 1 : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
            }
        }
        List<Block> out = new ArrayList<>();
        int i = 0;
        int j = 0;
        while (i < a.size()) {
            if (j < b.size() && a.get(i).equals(b.get(j))) {
                i++;
                j++;
            } else if (j < b.size() && lcs[i][j + 1] >= lcs[i + 1][j]) {
                j++;
            } else {
                out.add(a.get(i));
                i++;
            }
        }
        return out;
    }
}
