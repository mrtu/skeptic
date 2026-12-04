package dev.joao.skeptic.analyse.facts;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.analyse.internal.facts.TextSignalFactProvider;
import dev.joao.skeptic.core.facts.Fact;
import dev.joao.skeptic.core.facts.FactContext;
import dev.joao.skeptic.core.facts.FactKind;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.git.*;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TextSignalFactProviderTest {

    @Test
    void detectsBroadCatch() {
        String line = "} catch (Exception e) {";
        List<Fact> facts = provideFacts(line);

        assertThat(facts).hasSize(1);
        assertThat(facts.get(0).kind()).isEqualTo(FactKind.TEXT_SIGNAL);
        assertThat(facts.get(0).title()).contains("Broad catch");
    }

    @Test
    void ignoresCatchInComments() {
        String line = "// catch (Exception e) should be avoided";
        List<Fact> facts = provideFacts(line);

        assertThat(facts).isEmpty();
    }

    @Test
    void detectsDisabledAnnotation() {
        String line = "@Disabled(\"Flaky test\")";
        List<Fact> facts = provideFacts(line);

        assertThat(facts).hasSize(1);
        assertThat(facts.get(0).kind()).isEqualTo(FactKind.TEXT_SIGNAL);
        assertThat(facts.get(0).title()).contains("@Disabled");
    }

    @Test
    void detectsTodoWithoutTicket() {
        String line = "// TODO fix this later";
        List<Fact> facts = provideFacts(line);

        assertThat(facts).hasSize(1);
        assertThat(facts.get(0).kind()).isEqualTo(FactKind.TEXT_SIGNAL);
        assertThat(facts.get(0).title()).contains("TODO without ticket");
    }

    @Test
    void allowsTodoWithTicket() {
        String line = "// TODO PROJ-123: fix this later";
        List<Fact> facts = provideFacts(line);

        assertThat(facts).isEmpty();
    }

    private List<Fact> provideFacts(String... addedLines) {
        TextSignalFactProvider provider = new TextSignalFactProvider();
        return provider.provide(contextWithLines(addedLines));
    }

    private FactContext contextWithLines(String... lines) {
        CommitSha head = new CommitSha("a".repeat(40));
        CommitSha base = new CommitSha("b".repeat(40));

        List<DiffLine> diffLines = new java.util.ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            diffLines.add(DiffLine.added(i + 1, lines[i]));
        }

        Hunk hunk = new Hunk(1, 0, 1, lines.length, diffLines);

        FileDiff file = new FileDiff(
                ChangeType.MODIFIED,
                Optional.of(new RepoPath("Test.java")),
                Optional.of(new RepoPath("Test.java")),
                Optional.of("100644"),
                Optional.of("100644"),
                0,
                false,
                List.of(hunk));

        PrDiff diff = new PrDiff(base, head, List.of(file));

        ReviewScope scope =
                new ReviewScope(JobId.of("01ARZ3NDEKTSV4RRFFQ69G5FAV"), new PrNumber(101), base, head, Set.of());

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
                List.of(),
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

        return new FactContext(scope, snapshot, diff);
    }
}
