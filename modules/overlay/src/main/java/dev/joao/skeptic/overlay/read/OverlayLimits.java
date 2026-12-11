package dev.joao.skeptic.overlay.read;

import java.time.Duration;

/**
 * Bounds on what the reader takes from the overlay checkout, which is untrusted input (DESIGN §14).
 *
 * @param maxFileBytes a file larger than this is skipped with an error
 * @param maxEntriesPerFile entries past this many in one file (symbols, findings, surfaces, dependencies) are dropped
 *     with an error
 * @param maxModules modules past this many, in path order, are dropped with an error
 * @param maxNoteChars note text (contract, logic, flag, finding summary) is cut to this many characters
 * @param reloadInterval files are checked for changes at most this often, on the injected clock
 * @param maxCompareBytes a file larger than this at either commit is taken as changed without reading it
 * @param maxTotalBytes module files past this many bytes in all, in path order, are skipped
 * @param maxTotalEntries module files that would bring the entries of all files past this many are skipped. An entry
 *     is a symbol, flag, finding, piece of evidence, surface or dependency
 * @param walkInterval the checkout is walked for modules added or removed at most this often, on the injected clock.
 *     Files already loaded are checked every {@code reloadInterval}
 * @param maxWalkDirectories a walk stops after this many directories, with an error, keeping the modules it found
 */
public record OverlayLimits(
        long maxFileBytes,
        int maxEntriesPerFile,
        int maxModules,
        int maxNoteChars,
        Duration reloadInterval,
        long maxCompareBytes,
        long maxTotalBytes,
        int maxTotalEntries,
        Duration walkInterval,
        int maxWalkDirectories) {
    public OverlayLimits {
        if (maxFileBytes < 1
                || maxEntriesPerFile < 1
                || maxModules < 1
                || maxNoteChars < 1
                || maxCompareBytes < 1
                || maxTotalBytes < 1
                || maxTotalEntries < 1
                || maxWalkDirectories < 1) {
            throw new IllegalArgumentException("overlay limits must be positive");
        }
        if (reloadInterval.isNegative() || walkInterval.isNegative()) {
            throw new IllegalArgumentException(
                    "intervals must not be negative: " + reloadInterval + ", " + walkInterval);
        }
    }

    /**
     * 16 MiB files, 50,000 entries a file, 500 modules, 2,000-character notes, a check every 3 seconds, 64 MiB and
     * 250,000 entries in all, and a walk for new modules every minute over at most 200,000 directories.
     */
    public static OverlayLimits defaults() {
        return new OverlayLimits(
                16L << 20,
                50_000,
                500,
                2_000,
                Duration.ofSeconds(3),
                8L << 20,
                64L << 20,
                250_000,
                Duration.ofMinutes(1),
                200_000);
    }

    public OverlayLimits withMaxFileBytes(long bytes) {
        return new OverlayLimits(
                bytes,
                maxEntriesPerFile,
                maxModules,
                maxNoteChars,
                reloadInterval,
                maxCompareBytes,
                maxTotalBytes,
                maxTotalEntries,
                walkInterval,
                maxWalkDirectories);
    }

    public OverlayLimits withMaxEntriesPerFile(int entries) {
        return new OverlayLimits(
                maxFileBytes,
                entries,
                maxModules,
                maxNoteChars,
                reloadInterval,
                maxCompareBytes,
                maxTotalBytes,
                maxTotalEntries,
                walkInterval,
                maxWalkDirectories);
    }

    public OverlayLimits withMaxModules(int modules) {
        return new OverlayLimits(
                maxFileBytes,
                maxEntriesPerFile,
                modules,
                maxNoteChars,
                reloadInterval,
                maxCompareBytes,
                maxTotalBytes,
                maxTotalEntries,
                walkInterval,
                maxWalkDirectories);
    }

    public OverlayLimits withMaxNoteChars(int chars) {
        return new OverlayLimits(
                maxFileBytes,
                maxEntriesPerFile,
                maxModules,
                chars,
                reloadInterval,
                maxCompareBytes,
                maxTotalBytes,
                maxTotalEntries,
                walkInterval,
                maxWalkDirectories);
    }

    public OverlayLimits withMaxTotalBytes(long bytes) {
        return new OverlayLimits(
                maxFileBytes,
                maxEntriesPerFile,
                maxModules,
                maxNoteChars,
                reloadInterval,
                maxCompareBytes,
                bytes,
                maxTotalEntries,
                walkInterval,
                maxWalkDirectories);
    }

    public OverlayLimits withMaxTotalEntries(int entries) {
        return new OverlayLimits(
                maxFileBytes,
                maxEntriesPerFile,
                maxModules,
                maxNoteChars,
                reloadInterval,
                maxCompareBytes,
                maxTotalBytes,
                entries,
                walkInterval,
                maxWalkDirectories);
    }

    public OverlayLimits withMaxWalkDirectories(int directories) {
        return new OverlayLimits(
                maxFileBytes,
                maxEntriesPerFile,
                maxModules,
                maxNoteChars,
                reloadInterval,
                maxCompareBytes,
                maxTotalBytes,
                maxTotalEntries,
                walkInterval,
                directories);
    }
}
