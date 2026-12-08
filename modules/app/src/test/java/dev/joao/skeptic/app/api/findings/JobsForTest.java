package dev.joao.skeptic.app.api.findings;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.jobs.JobPriority;
import java.time.Instant;
import java.util.Optional;
import java.util.OptionalInt;

/** Job rows for tests that look at a PR's jobs. */
final class JobsForTest {

    private JobsForTest() {}

    static Job job(String type, String status) {
        return new Job(
                JobId.of("01ARZ3NDEKTSV4RRFFQ69G5FAV"),
                JobType.valueOf(type),
                OptionalInt.of(1),
                Optional.of("a".repeat(40)),
                "{}",
                "hash",
                JobStatus.valueOf(status),
                JobPriority.USER,
                1,
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                Optional.empty(),
                OptionalInt.empty(),
                OptionalInt.empty(),
                OptionalInt.empty(),
                Instant.parse("2026-12-01T10:00:00Z"),
                Optional.empty(),
                Optional.empty(),
                Optional.empty());
    }
}
