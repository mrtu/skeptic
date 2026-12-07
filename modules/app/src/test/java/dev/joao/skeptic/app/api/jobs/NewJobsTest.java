package dev.joao.skeptic.app.api.jobs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.testing.InMemoryPrSnapshots;
import dev.joao.skeptic.jobs.EnqueueRequest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.web.ErrorResponseException;

/**
 * SYNC params as the API stores them for {@code SyncHandler}. X1: {@code oldBase} and {@code oldHead} name the
 * previous review, so a re-review whose review file is elsewhere still records {@code rebase_check.sh}.
 */
class NewJobsTest {

    private static final String OLD_BASE = "a".repeat(40);
    private static final String OLD_HEAD = "b".repeat(40);

    @Test
    void oldBaseAndOldHeadAreKeptForTheSyncHandler() {
        EnqueueRequest request = sync(Map.of("oldBase", OLD_BASE, "oldHead", OLD_HEAD));

        assertThat(request.params())
                .isEqualTo("{\"baseRef\":\"master\",\"oldBase\":\"" + OLD_BASE + "\",\"oldHead\":\"" + OLD_HEAD
                        + "\",\"pr\":7,\"stackParents\":[]}");
    }

    @Test
    void withoutThemTheParamsNameNoPreviousReview() {
        assertThat(sync(Map.of()).params()).isEqualTo("{\"baseRef\":\"master\",\"pr\":7,\"stackParents\":[]}");
    }

    @Test
    void oneWithoutTheOtherOrAnythingButAFullShaIsRefused() {
        Map<String, Object> nullHead = new LinkedHashMap<>();
        nullHead.put("oldBase", OLD_BASE);
        nullHead.put("oldHead", null);
        for (Map<String, Object> params : List.of(
                Map.<String, Object>of("oldBase", OLD_BASE),
                Map.<String, Object>of("oldHead", OLD_HEAD),
                Map.<String, Object>of("oldBase", OLD_BASE.toUpperCase(java.util.Locale.ROOT), "oldHead", OLD_HEAD),
                Map.<String, Object>of("oldBase", OLD_BASE, "oldHead", OLD_HEAD.substring(1)),
                Map.<String, Object>of("oldBase", OLD_BASE, "oldHead", 42),
                Map.<String, Object>of("oldBase", "--upload-pack=x", "oldHead", OLD_HEAD),
                nullHead)) {
            assertThatThrownBy(() -> sync(params))
                    .as("%s", params)
                    .isInstanceOfSatisfying(
                            ErrorResponseException.class,
                            e -> assertThat(e.getStatusCode().value()).isEqualTo(400));
        }
    }

    private static EnqueueRequest sync(Map<String, Object> params) {
        return NewJobs.toRequest(
                new NewJobs.NewJob(JobType.SYNC, 7, null, new LinkedHashMap<>(params)), new InMemoryPrSnapshots());
    }
}
