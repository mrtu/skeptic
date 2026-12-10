package dev.joao.skeptic.core.job;

import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * Where modules report job progress. The sequence number and time are assigned by the implementation.
 *
 * <p>Implementation: {@code jobs}. Fake: {@code RecordingJobEvents}.
 */
public interface JobEvents {
    JobEvent emit(JobId job, String type, String summary, OptionalLong traceOffset);

    default JobEvent emit(JobId job, String type, String summary) {
        return emit(job, type, summary, OptionalLong.empty());
    }

    /**
     * Emits an event with a structured {@link JobEvent#detail()}. The jobs module stores details up to 2 KB of
     * JSON and refuses larger ones. This default drops the detail, for implementations that keep none.
     *
     * @throws IllegalArgumentException for a detail {@link JobEvent#checkedDetail} refuses, or one over the jobs module's
     *     limit
     */
    default JobEvent emit(
            JobId job, String type, String summary, Optional<Map<String, Object>> detail, OptionalLong traceOffset) {
        detail.ifPresent(JobEvent::checkedDetail);
        return emit(job, type, summary, traceOffset);
    }
}
