package dev.joao.skeptic.app.api.jobs;

import dev.joao.skeptic.app.config.SkepticProperties;
import dev.joao.skeptic.core.id.Ulid;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.jobs.JobQueue;
import java.nio.file.Path;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /api/jobs/{id}/replay-misses}: the replay shim's logs of a job's run directory (X4-2), the calls sync
 * did not record and the calls made more often than recorded. A job with no run directory, or whose run directory
 * expired, has empty logs.
 */
@RestController
public class ReplayLogsController {

    private final JobQueue queue;
    private final Path runRoot;

    public ReplayLogsController(JobQueue queue, SkepticProperties skeptic) {
        this.queue = queue;
        this.runRoot = skeptic.runRoot().toAbsolutePath().normalize();
    }

    @GetMapping(path = "/api/jobs/{id}/replay-misses", produces = MediaType.APPLICATION_JSON_VALUE)
    public ReplayLogs.Logs replayMisses(@PathVariable("id") String id) {
        if (!Ulid.isValid(id)) {
            throw ApiProblems.notFound("No job " + id);
        }
        JobId job = JobId.of(id);
        if (queue.findById(job).isEmpty()) {
            throw ApiProblems.notFound("No job " + id);
        }
        // A ULID is a single path element, so the directory is always under the run root
        return ReplayLogs.read(runRoot.resolve(job.value()));
    }
}
