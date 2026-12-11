package dev.joao.skeptic.index;

import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.index.entry.EntryPointCheck;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

/**
 * Everything {@code index.db} records about one commit's index run ({@code commit_index}, DESIGN §12).
 *
 * @param files source files indexed, generated files excluded
 * @param generatedFiles Immutables sources generated and bound alongside
 * @param resolutionRate strict resolution of calls into the repository's own code, 0 to 1 (S1)
 * @param callSites call sites seen, resolved or not
 * @param unresolvedTypes unresolved call sites per receiver package
 * @param missingArtifacts {@code maven_install.json} artefacts whose jar the Bazel cache doesn't hold
 * @param compileErrors compile errors JDT reported, including generator gaps such as gRPC stubs
 * @param error why the run failed, or a note on a degraded run (no generation, no classpath)
 * @param heapPeakBytes the highest heap in use sampled during the bind, uncollected garbage and other work in the JVM
 *     included. Never above {@code -Xmx}, unlike S1's sum of pool peaks
 * @param skippedUnits source files whose extraction failed, so their facts are missing (each is named in the note)
 * @param run the run's row id in {@code commit_index}, never reused. 0 for a report not read from the store
 * @param entryPointCheck the counts of the GraphQL schema check, absent when the commit has no schema file that
 *     parsed. The fields are {@link IndexStore#entryPointCheck}'s
 */
public record IndexReport(
        CommitSha commit,
        IndexStatus.State state,
        int files,
        int generatedFiles,
        double resolutionRate,
        int callSites,
        Map<String, Integer> unresolvedTypes,
        List<String> missingArtifacts,
        int compileErrors,
        Optional<String> error,
        Instant startedAt,
        Optional<Instant> finishedAt,
        Optional<Duration> duration,
        OptionalLong heapPeakBytes,
        int skippedUnits,
        long run,
        Optional<EntryPointCheck.Summary> entryPointCheck) {
    public IndexReport {
        unresolvedTypes = Map.copyOf(unresolvedTypes);
        missingArtifacts = List.copyOf(missingArtifacts);
    }

    /** A report without a schema check. */
    public IndexReport(
            CommitSha commit,
            IndexStatus.State state,
            int files,
            int generatedFiles,
            double resolutionRate,
            int callSites,
            Map<String, Integer> unresolvedTypes,
            List<String> missingArtifacts,
            int compileErrors,
            Optional<String> error,
            Instant startedAt,
            Optional<Instant> finishedAt,
            Optional<Duration> duration,
            OptionalLong heapPeakBytes,
            int skippedUnits,
            long run) {
        this(
                commit,
                state,
                files,
                generatedFiles,
                resolutionRate,
                callSites,
                unresolvedTypes,
                missingArtifacts,
                compileErrors,
                error,
                startedAt,
                finishedAt,
                duration,
                heapPeakBytes,
                skippedUnits,
                run,
                Optional.empty());
    }

    /** A report with no skipped units, not read from the store. */
    public IndexReport(
            CommitSha commit,
            IndexStatus.State state,
            int files,
            int generatedFiles,
            double resolutionRate,
            int callSites,
            Map<String, Integer> unresolvedTypes,
            List<String> missingArtifacts,
            int compileErrors,
            Optional<String> error,
            Instant startedAt,
            Optional<Instant> finishedAt,
            Optional<Duration> duration,
            OptionalLong heapPeakBytes) {
        this(
                commit,
                state,
                files,
                generatedFiles,
                resolutionRate,
                callSites,
                unresolvedTypes,
                missingArtifacts,
                compileErrors,
                error,
                startedAt,
                finishedAt,
                duration,
                heapPeakBytes,
                0,
                0);
    }

    public IndexStatus status() {
        return new IndexStatus(commit, state, files, resolutionRate, unresolvedTypes, skippedUnits, run);
    }
}
