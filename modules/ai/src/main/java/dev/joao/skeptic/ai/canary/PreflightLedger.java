package dev.joao.skeptic.ai.canary;

import dev.joao.skeptic.ai.internal.canary.FilePreflightLedger;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Optional;

/** Pre-flight results per (CLI version, settings template hash). */
public interface PreflightLedger {
    void record(PreflightResult result) throws IOException;

    /** The most recent result for this CLI version and template, if any. */
    Optional<PreflightResult> latest(String cliVersion, String templateHash) throws IOException;

    /**
     * Notes a canary run stopped at its time limit, which is not a result, and returns how many such runs in a row
     * there have been for its CLI version and key since the last recorded result, this one included (F11-3). A
     * ledger that keeps no notes answers 1, so a timeout is never recorded.
     */
    default int noteTimeout(PreflightResult timedOut) throws IOException {
        return 1;
    }

    /** A ledger kept as JSON lines in {@code file}, for example {@code ~/.skeptic/preflight.jsonl}. */
    static PreflightLedger file(Path file) {
        return new FilePreflightLedger(file);
    }
}
