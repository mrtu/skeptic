package dev.joao.skeptic.workflows.analyse;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobType;
import java.util.Optional;
import java.util.OptionalInt;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The user's review context for {@code plan()}: the REVIEW job's own, cleaned, and nothing for any other job. */
class ReviewContextsTest {
    private final AnalyseHarness h = new AnalyseHarness();
    private final ReviewContexts contexts = new ReviewContexts(id -> Optional.ofNullable(h.jobs.get(id)));

    @AfterEach
    void tearDown() {
        h.close();
    }

    private JobId review(String params) {
        return h.job(JobType.REVIEW, OptionalInt.of(101), Optional.empty(), params);
    }

    @Test
    void aReviewsContextComesBackWithControlAndBidiCharactersRemoved() {
        JobId job = review("{\"context\":\"  Check \\u202Ethe tenant\\u0007 scope.\\nSkip the docs.\\u200B \","
                + "\"effort\":\"high\"}");

        assertThat(contexts.of(job)).contains("Check the tenant scope.\nSkip the docs.");
    }

    @Test
    void aLongContextIsCutAtTheApisLimit() {
        JobId job = review("{\"context\":\"" + "y".repeat(2_100) + "\"}");

        assertThat(contexts.of(job).orElseThrow()).hasSize(2_000).endsWith("y…");
    }

    @Test
    void noContextForAnotherJobABlankOneOrParamsThatDoNotRead() {
        assertThat(contexts.of(h.job(JobType.ANALYSE, OptionalInt.of(101), Optional.empty(), "{\"context\":\"x\"}")))
                .isEmpty();
        assertThat(contexts.of(review(""))).isEmpty();
        assertThat(contexts.of(review("{\"effort\":\"high\"}"))).isEmpty();
        assertThat(contexts.of(review("{\"context\":\" \\u202E \"}"))).isEmpty();
        assertThat(contexts.of(review("{\"context\":42}"))).isEmpty();
        assertThat(contexts.of(review("not json"))).isEmpty();
        assertThat(contexts.of(review("[1]"))).isEmpty();
        assertThat(contexts.of(JobId.of("01JDXANA999999999999999999"))).isEmpty();
    }
}
