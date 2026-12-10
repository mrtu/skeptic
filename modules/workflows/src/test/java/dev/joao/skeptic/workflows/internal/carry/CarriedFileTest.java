package dev.joao.skeptic.workflows.internal.carry;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.reviewfile.DispositionRow;
import dev.joao.skeptic.reviewfile.LogEntry;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import dev.joao.skeptic.reviewfile.ReviewFileView;
import dev.joao.skeptic.reviewfile.ReviewFileWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The carried file over the re-review fixture: every id keeps its disposition, open, regressed or closed. */
final class CarriedFileTest {
    private static final CommitSha FROM = CommitSha.of("96c6d8484715281fdbe6dd51828350e4a113ae41");
    private static final CommitSha TO = CommitSha.of("4f8b569e6a78e428133e7df8104d73f2fe2499b5");
    private static final CommitSha BASE = CommitSha.of("98d2389aee156c33433c0975ebfd57d8e5453add");
    private static final CarriedFile.Target TARGET =
            new CarriedFile.Target(FROM, TO, BASE, OffsetDateTime.parse("2026-01-11T12:30:00+01:00"));

    @Test
    void everyIdKeepsItsNewestDispositionWithTheCarriedRationale() throws IOException {
        ReviewFile file = parse("NO-ISSUE_pr_101_rereview.md");

        CarriedFile.Built built = CarriedFile.carry(file, TARGET, LocalDate.parse("2026-12-10"));

        ReviewFileView view = carried(built).buildView();
        LogEntry newest = view.logEntries().getFirst();
        assertThat(newest.kind()).isEqualTo("human pass");
        assertThat(newest.date()).isEqualTo(LocalDate.parse("2026-12-10"));
        assertThat(TO.hex()).startsWith(newest.sha().replace("`", ""));
        assertThat(newest.verdict()).contains("Approve");
        Map<String, Disposition> rows = new LinkedHashMap<>();
        for (DispositionRow row : newest.dispositions()) {
            rows.put(row.id().toString(), row.disposition());
            assertThat(row.rationale())
                    .isEqualTo("Carried forward: rebase only (rebase_check.sh found the same changes, `96c6d84` →"
                            + " `4f8b569`)");
        }
        assertThat(rows)
                .containsOnly(
                        Map.entry("101-W1", Disposition.FIXED),
                        Map.entry("101-W2", Disposition.OPEN),
                        Map.entry("101-W3", Disposition.REGRESSED),
                        Map.entry("101-S1", Disposition.NOT_RELEVANT),
                        Map.entry("101-S2", Disposition.OPEN),
                        Map.entry("101-N1", Disposition.VOIDED));
        assertThat(((CarriedFile.Built.Carried) built).rows()).isEqualTo(6);
        var metadata = view.metadata().orElseThrow();
        assertThat(metadata.reviewedAtHead()).contains(TO.hex());
        assertThat(metadata.baseSha()).hasValueSatisfying(b -> assertThat(b).contains(BASE.hex()));
        assertThat(metadata.headCommitted()).contains(OffsetDateTime.parse("2026-01-11T12:30:00+01:00"));
        // R004 of the real linter: never performed before the head it covers was committed
        assertThat(metadata.reviewPerformed()).contains(LocalDate.parse("2026-12-10"));
        String text =
                new String(ReviewFileWriter.create().write(carried(built)), java.nio.charset.StandardCharsets.UTF_8);
        assertThat(text).contains("| Head committed | 2026-01-11 12:30:00 +01:00 |");
        assertThat(CarriedFile.isCarriedTo(carried(built), TO)).isTrue();
        assertThat(CarriedFile.isCarriedTo(carried(built), FROM)).isFalse();
        assertThat(CarriedFile.isCarriedTo(file, FROM)).isFalse();
        assertThat(CarriedFile.carriedFrom(carried(built))).contains("96c6d84");
    }

    /**
     * Wave UXb review, F24-1: a head committed {@code 2026-12-08 01:00 +09:00}, carried at 16:30 UTC on the 7th, was
     * dated the 7th, before the head's own date, and the real linter failed it (R004) until UTC midnight. The pass is
     * dated the later of today and the head's date in its own zone, as the linter reads it.
     */
    @Test
    void thePassIsNeverDatedBeforeTheHeadsOwnCommitDate() throws IOException {
        ReviewFile file = parse("NO-ISSUE_pr_101_rereview.md");
        CarriedFile.Target ahead =
                new CarriedFile.Target(FROM, TO, BASE, OffsetDateTime.parse("2026-12-08T01:00:00+09:00"));

        ReviewFile carried = carried(CarriedFile.carry(file, ahead, LocalDate.parse("2026-12-07")));

        assertThat(carried.buildView().logEntries().getFirst().date()).isEqualTo(LocalDate.parse("2026-12-08"));
        assertThat(carried.buildView().metadata().orElseThrow().reviewPerformed())
                .contains(LocalDate.parse("2026-12-08"));
        assertThat(carried(CarriedFile.carry(file, ahead, LocalDate.parse("2026-12-09")))
                        .buildView()
                        .logEntries()
                        .getFirst()
                        .date())
                .as("today, when it is the later")
                .isEqualTo(LocalDate.parse("2026-12-09"));
    }

    @Test
    void theEntryIsNeverDatedBeforeTheNewestOne() throws IOException {
        ReviewFile file = parse("NO-ISSUE_pr_101_rereview.md");

        CarriedFile.Built built = CarriedFile.carry(file, TARGET, LocalDate.parse("2026-01-01"));

        assertThat(carried(built).buildView().logEntries().getFirst().date()).isEqualTo(LocalDate.parse("2026-01-12"));
    }

    @Test
    void aFileWithoutAVerdictIsRefused() throws IOException {
        String text = Files.readString(fixture("NO-ISSUE_pr_101_rereview.md")).replace("| Verdict | Approve |", "");
        ReviewFile file = ReviewFileParser.create()
                .parse(text.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .file()
                .orElseThrow();

        CarriedFile.Built built = CarriedFile.carry(file, TARGET, LocalDate.parse("2026-12-10"));

        assertThat(built)
                .isInstanceOfSatisfying(
                        CarriedFile.Built.Refused.class,
                        r -> assertThat(r.reasons()).anyMatch(reason -> reason.contains("Verdict")));
    }

    private static ReviewFile carried(CarriedFile.Built built) {
        assertThat(built).isInstanceOf(CarriedFile.Built.Carried.class);
        return ((CarriedFile.Built.Carried) built).file();
    }

    private static ReviewFile parse(String name) {
        return ReviewFileParser.create().parse(fixture(name)).file().orElseThrow();
    }

    private static Path fixture(String name) {
        Path current = Path.of("").toAbsolutePath();
        while (current != null) {
            Path candidate = current.resolve("fixtures/review-files").resolve(name);
            if (Files.exists(candidate)) {
                return candidate;
            }
            current = current.getParent();
        }
        throw new AssertionError("fixture not found: " + name);
    }
}
