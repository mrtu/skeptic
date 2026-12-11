package dev.joao.skeptic.workflows.review;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.findings.FindingMerger;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.events.Actor;
import dev.joao.skeptic.findings.events.EventOperation;
import dev.joao.skeptic.findings.events.FindingEvent;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A review's merge, and its re-merge at the next start, are the review job's in the findings' history (THR-1's
 * request, done in THR-4): never Skeptic's {@code SYSTEM}.
 */
class ReviewActorsTest {
    @TempDir
    Path temp;

    private ReviewHarness h;

    @BeforeEach
    void setUp() throws Exception {
        h = new ReviewHarness(temp);
    }

    @AfterEach
    void tearDown() {
        h.close();
    }

    private List<FindingEvent> history() {
        FindingKey key =
                h.findings.query().findings(ReviewHarness.PR).getFirst().key();
        return FindingsModule.events(h.db.dataSource(), h.ids).of(key, Optional.empty(), 100);
    }

    @Test
    void aReviewsMergeIsMadeByTheReviewJob() throws Exception {
        JobId job = h.job();

        assertThat(h.handler().review(job, new ReviewContext()).status()).isEqualTo(JobStatus.SUCCEEDED);

        assertThat(history())
                .filteredOn(e -> e.operation() == EventOperation.CREATED)
                .singleElement()
                .satisfies(e -> assertThat(e.actor()).isEqualTo(Actor.reviewJob(job)));
        assertThat(history()).noneMatch(e -> e.actor().kind() == Actor.Kind.SYSTEM);
    }

    @Test
    void aReMergeAtTheNextStartIsMadeByTheReviewJob() throws Exception {
        h.mergers = real -> new FindingMerger() {
            @Override
            public List<MergedFinding> mergeAndPersist(
                    dev.joao.skeptic.core.model.PrNumber pr,
                    dev.joao.skeptic.reviewfile.ReviewFileView file,
                    JobId job) {
                throw new IllegalStateException("SQLITE_BUSY");
            }

            @Override
            public List<MergedFinding> mergeAndPersist(
                    dev.joao.skeptic.core.model.PrNumber pr,
                    dev.joao.skeptic.reviewfile.ReviewFileView file,
                    JobId job,
                    Actor actor,
                    EventOperation operation) {
                throw new IllegalStateException("SQLITE_BUSY");
            }
        };
        JobId job = h.job();
        assertThat(h.handler().review(job, new ReviewContext()).reasonCode()).contains("MERGE_FAILED");
        h.mergers = real -> real;

        assertThat(h.handler().remergePromoted()).isEqualTo(1);

        assertThat(history())
                .filteredOn(e -> e.operation() == EventOperation.CREATED)
                .singleElement()
                .satisfies(e -> assertThat(e.actor()).isEqualTo(Actor.reviewJob(job)));
    }
}
