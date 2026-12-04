package dev.joao.skeptic.core.job;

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
}
