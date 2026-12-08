package dev.joao.skeptic.app.mcp;

import dev.joao.skeptic.core.facts.FactsStore;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.core.testing.InMemoryFactsStore;
import dev.joao.skeptic.core.testing.InMemoryFindings;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * Fakes for the ports {@code McpWiring} takes by type, with two PRs: A (#1, head commit {@code a}, file
 * {@code only-in-a.txt}) and B (#2, head commit {@code b}, file {@code only-in-b.txt}). Primary, so they win over the
 * real beans of APP-2's wiring classes. The clock is a {@link MutableClock}. Tokens expire on a monotonic source, not on it (X4-1).
 */
@TestConfiguration(proxyBeanMethods = false)
public class McpTestBeans {

    static final InMemoryGit GIT = InMemoryGit.of(new RepoSpec(
            List.of(
                    new RepoSpec.CommitSpec("a", List.of(), Map.of("only-in-a.txt", "secret of A\n"), Map.of()),
                    new RepoSpec.CommitSpec("b", List.of(), Map.of("only-in-b.txt", "secret of B\n"), Map.of())),
            Map.of()));

    static final ReviewScope SCOPE_A = scope("01JDTEST00000000000000000A", 1, GIT.sha("a"));
    static final ReviewScope SCOPE_B = scope("01JDTEST00000000000000000B", 2, GIT.sha("b"));

    @Bean
    @Primary
    MutableClock mcpTestClock() {
        return new MutableClock();
    }

    @Bean
    @Primary
    PrSnapshots mcpTestSnapshots(Clock clock) {
        InMemoryPrSnapshots snapshots = new InMemoryPrSnapshots();
        snapshots.save(snapshot(1, "Title of A", GIT.sha("a"), clock));
        snapshots.save(snapshot(2, "Title of B", GIT.sha("b"), clock));
        return snapshots;
    }

    @Bean
    @Primary
    FactsStore mcpTestFacts() {
        return new InMemoryFactsStore();
    }

    /** One bean for {@link dev.joao.skeptic.core.git.GitObjects} and {@link dev.joao.skeptic.core.git.DiffSource}. */
    @Bean
    @Primary
    InMemoryGit mcpTestGit() {
        return GIT;
    }

    /** Also a {@link dev.joao.skeptic.core.finding.FindingQuery}, so tests can see what was submitted. */
    @Bean
    @Primary
    InMemoryFindings mcpTestFindings(Clock clock) {
        return new InMemoryFindings(GIT, GIT, new UlidGenerator(clock));
    }

    private static PrSnapshot snapshot(int number, String title, CommitSha head, Clock clock) {
        PrContext context = new PrContext(
                PrNumber.of(number),
                title,
                "alice",
                "body of " + title,
                "open",
                "main",
                head,
                List.of(),
                List.of(),
                List.of(),
                List.of());
        return new PrSnapshot(
                PrNumber.of(number),
                title,
                "alice",
                "https://github.com/o/r/pull/" + number,
                "main",
                head,
                head,
                head,
                clock.instant(),
                context);
    }

    private static ReviewScope scope(String job, int pr, CommitSha sha) {
        return new ReviewScope(JobId.of(job), PrNumber.of(pr), sha, sha, Set.of());
    }
}
