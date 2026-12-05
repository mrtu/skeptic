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

    /** A ledger kept as JSON lines in {@code file}, for example {@code ~/.skeptic/preflight.jsonl}. */
    static PreflightLedger file(Path file) {
        return new FilePreflightLedger(file);
    }
}
