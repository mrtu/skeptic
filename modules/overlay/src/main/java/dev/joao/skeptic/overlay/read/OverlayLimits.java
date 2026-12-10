package dev.joao.skeptic.overlay.read;

import java.time.Duration;

/**
 * Bounds on what the reader takes from the overlay checkout, which is untrusted input (DESIGN §14).
 *
 * @param maxFileBytes a file larger than this is skipped with an error
 * @param maxEntriesPerFile entries past this many in one file (symbols, findings, surfaces, dependencies) are dropped
 *     with an error
 * @param maxModules modules past this many in {@code global-index.yaml} are dropped with an error
 * @param maxNoteChars note text (contract, logic, flag, finding summary) is cut to this many characters
 * @param reloadInterval files are checked for changes at most this often, on the injected clock
 * @param maxCompareBytes a file larger than this at either commit is taken as changed without reading it
 */
public record OverlayLimits(
        long maxFileBytes,
        int maxEntriesPerFile,
        int maxModules,
        int maxNoteChars,
        Duration reloadInterval,
        long maxCompareBytes) {
    public OverlayLimits {
        if (maxFileBytes < 1 || maxEntriesPerFile < 1 || maxModules < 1 || maxNoteChars < 1 || maxCompareBytes < 1) {
            throw new IllegalArgumentException("overlay limits must be positive");
        }
        if (reloadInterval.isNegative()) {
            throw new IllegalArgumentException("reload interval must not be negative: " + reloadInterval);
        }
    }

    /** 16 MiB files, 50,000 entries a file, 500 modules, 2,000-character notes, a check every 3 seconds. */
    public static OverlayLimits defaults() {
        return new OverlayLimits(16L << 20, 50_000, 500, 2_000, Duration.ofSeconds(3), 8L << 20);
    }

    public OverlayLimits withMaxFileBytes(long bytes) {
        return new OverlayLimits(bytes, maxEntriesPerFile, maxModules, maxNoteChars, reloadInterval, maxCompareBytes);
    }

    public OverlayLimits withMaxEntriesPerFile(int entries) {
        return new OverlayLimits(maxFileBytes, entries, maxModules, maxNoteChars, reloadInterval, maxCompareBytes);
    }

    public OverlayLimits withMaxNoteChars(int chars) {
        return new OverlayLimits(maxFileBytes, maxEntriesPerFile, maxModules, chars, reloadInterval, maxCompareBytes);
    }
}
