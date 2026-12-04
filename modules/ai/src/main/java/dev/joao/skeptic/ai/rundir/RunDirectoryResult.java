package dev.joao.skeptic.ai.rundir;

import java.util.List;

/** Result of building a run directory. */
public sealed interface RunDirectoryResult permits RunDirectoryResult.Valid, RunDirectoryResult.Invalid {
    /** Successfully built run directory. */
    record Valid(RunDirectory directory) implements RunDirectoryResult {}

    /** Invalid settings or build failure. Never launch a job with invalid settings. */
    record Invalid(List<String> reasons) implements RunDirectoryResult {}
}
