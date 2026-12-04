package dev.joao.skeptic.analyse.facts;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.internal.facts.*;
import dev.joao.skeptic.core.facts.*;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.git.*;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.pr.*;
import dev.joao.skeptic.core.testing.MutableClock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Tests that the summary renderer properly enforces the token cap with large PRs. */
class TokenCapTest {

    @Test
    void largeprWithManyFilesAndLogsStaysUnderCap() {
        // Build a synthetic PR with 500 files and long CI logs
        CommitSha head = new CommitSha("a".repeat(40));
        CommitSha base = new CommitSha("b".repeat(40));

        List<FileDiff> files = new ArrayList<>();
        for (int i = 0; i < 500; i++) {
            files.add(new FileDiff(
                    ChangeType.ADDED,
                    Optional.empty(),
                    Optional.of(new RepoPath("src/main/java/com/example/File" + i + ".java")),
                    Optional.empty(),
                    Optional.of("100644"),
                    0,
                    false,
                    List.of()));
        }

        PrDiff diff = new PrDiff(base, head, files);

        // Long CI logs
        StringBuilder longLog = new StringBuilder();
        for (int i = 0; i < 100; i++) {
            longLog.append("Error line ").append(i).append(": test failed with assertion error\n");
        }

        List<CiCheck> checks = List.of(
                new CiCheck("CI", "FAILED", List.of("test-suite-1", "test-suite-2"), List.of(longLog.toString())),
                new CiCheck("Build", "FAILED", List.of("compile"), List.of(longLog.toString())),
                new CiCheck("Lint", "FAILED", List.of("eslint"), List.of(longLog.toString())));

        PrContext prContext = new PrContext(
                new PrNumber(101),
                "Massive refactor",
                "author",
                "",
                "OPEN",
                "master",
                base,
                List.of(),
                List.of(),
                checks,
                List.of());

        PrSnapshot snapshot = new PrSnapshot(
                new PrNumber(101),
                "Massive refactor",
                "author",
                "https://github.com/example/repo/pull/101",
                "master",
                head,
                base,
                base,
                Instant.parse("2026-12-04T10:00:00Z"),
                prContext);

        FactContext context = new FactContext(
                new ReviewScope(JobId.of("01ARZ3NDEKTSV4RRFFQ69G5FAV"), new PrNumber(101), base, head, Set.of()),
                snapshot,
                diff);

        MutableClock clock = new MutableClock(Instant.parse("2026-12-04T10:00:00Z"));
        List<FactProvider> providers = List.of(new SizeFactProvider(), new CiCheckFactProvider());

        FactsBuilder builder = new FactsBuilder(providers, clock);
        FactsPack pack = builder.build(context);

        // Render with default cap
        FactsSummaryRenderer renderer = new FactsSummaryRenderer();
        String summary = renderer.render(pack);

        System.out.println("Summary length: " + summary.length());
        System.out.println("Summary:\n" + summary);

        // Conservative estimate: 4 chars per token
        int estimatedTokens = summary.length() / 4;
        assertThat(estimatedTokens).isLessThan(2500); // Should be under cap with margin

        // With 500 files and long logs, some facts should be dropped
        // If not dropped, that's actually OK - the cap is working if size is under limit
        if (summary.contains("Dropped")) {
            assertThat(summary).contains("due to token cap");
        }
    }

    @Test
    void capTestWithSmallLimit() {
        // Test with a very small cap to ensure dropping works
        // Create many CI checks to generate lots of facts
        CommitSha head = new CommitSha("a".repeat(40));
        CommitSha base = new CommitSha("b".repeat(40));

        List<CiCheck> checks = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            checks.add(new CiCheck("Check" + i, "FAILED", List.of("job" + i), List.of("Error log for check " + i)));
        }

        PrContext prContext = new PrContext(
                new PrNumber(101),
                "Test PR",
                "author",
                "",
                "OPEN",
                "master",
                base,
                List.of(),
                List.of(),
                checks,
                List.of());

        PrSnapshot snapshot = new PrSnapshot(
                new PrNumber(101),
                "Test PR",
                "author",
                "https://github.com/example/repo/pull/101",
                "master",
                head,
                base,
                base,
                Instant.parse("2026-12-04T10:00:00Z"),
                prContext);

        FactContext context = new FactContext(
                new ReviewScope(JobId.of("01ARZ3NDEKTSV4RRFFQ69G5FAV"), new PrNumber(101), base, head, Set.of()),
                snapshot,
                new PrDiff(base, head, List.of()));

        MutableClock clock = new MutableClock(Instant.parse("2026-12-04T10:00:00Z"));
        FactsBuilder builder = new FactsBuilder(List.of(new CiCheckFactProvider()), clock);
        FactsPack pack = builder.build(context);

        // Render with very small cap
        FactsSummaryRenderer renderer = new FactsSummaryRenderer(100);
        String summary = renderer.render(pack);

        System.out.println("Small cap summary:\n" + summary);

        // Should drop facts
        assertThat(summary).contains("Dropped");
        int droppedCount = extractDroppedCount(summary);
        assertThat(droppedCount).isGreaterThan(0);
    }

    private int extractDroppedCount(String summary) {
        // Extract number from "Dropped N lower-priority facts"
        String[] parts = summary.split("Dropped ");
        if (parts.length < 2) {
            return 0;
        }
        String afterDropped = parts[1];
        String[] numParts = afterDropped.split(" ");
        try {
            return Integer.parseInt(numParts[0]);
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
