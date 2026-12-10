package dev.joao.skeptic.app.api.findings;

import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.findings.export.ExportResult;
import dev.joao.skeptic.findings.export.Exporter;
import dev.joao.skeptic.reviewfile.lint.LintViolation;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Whether a review file can take an export, as the exporter itself decides ({@link Exporter#refusal}): a file that
 * fails the linter is read-only (DESIGN §7.8), so {@code /review-file}'s flag and an export's refusal always agree.
 * Verdicts are kept per PR, content hash and linter version (the hash of {@code review_lint.py}), so a page load does
 * not run the linter again for a file that did not change, and a new linter lints again (A-4). A verdict is kept only
 * when the file still holds the caller's bytes after the exporter read it: a promotion in between would otherwise
 * file the new content's verdict under the old hash. A linter that could not run is not kept: it may be there on
 * the next load.
 */
public final class ReviewFileLint {

    /** What the workspace shows of a verdict. */
    public enum Status {
        PASSED,
        FAILED,
        /** The export can't be built: the linter could not run, or the file does not parse. Not a lint failure. */
        UNAVAILABLE
    }

    /**
     * A verdict.
     *
     * @param errors one line per lint error ({@code R014 line 12: ...}) for a failure, or why the export can't be
     *     built. The text quotes the file, so it is untrusted
     */
    public record Result(Status status, List<String> errors) {
        public Result {
            errors = List.copyOf(errors);
        }
    }

    /** How many verdicts are kept. */
    static final int CACHED = 32;

    /** Reads the file again after the exporter did. */
    @FunctionalInterface
    public interface FileReader {
        byte[] read(Path file) throws IOException;
    }

    private final Exporter exporter;
    private final Supplier<String> linterVersion;
    private final FileReader reader;
    private final Map<String, Result> cache = new LinkedHashMap<>(CACHED, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Result> eldest) {
            return size() > CACHED;
        }
    };

    /**
     * @param linterVersion changes when the linter does, see {@link #scriptHash}
     * @param reader reads the file again, to check the exporter linted the caller's bytes
     */
    public ReviewFileLint(Exporter exporter, Supplier<String> linterVersion, FileReader reader) {
        this.exporter = exporter;
        this.linterVersion = linterVersion;
        this.reader = reader;
    }

    /** The SHA-256 of the skill's {@code scripts/review_lint.py}, or {@code none} when it can't be read. */
    public static String scriptHash(Path skillDir) {
        try {
            return sha256(Files.readAllBytes(skillDir.resolve("scripts/review_lint.py")));
        } catch (IOException e) {
            return "none";
        }
    }

    /**
     * The verdict kept for these bytes, without running the linter: empty when none is kept (never linted, or pushed
     * out). For a status read that must not start a process per PR.
     */
    public Optional<Result> cached(PrNumber pr, byte[] bytes) {
        String key = pr.value() + ":" + sha256(bytes) + ":" + linterVersion.get();
        synchronized (cache) {
            return Optional.ofNullable(cache.get(key));
        }
    }

    /** The verdict for {@code file}, whose content is {@code bytes} as the caller read it. */
    public Result lint(PrNumber pr, Path file, byte[] bytes) {
        String hash = sha256(bytes);
        String key = pr.value() + ":" + hash + ":" + linterVersion.get();
        synchronized (cache) {
            Result cached = cache.get(key);
            if (cached != null) {
                return cached;
            }
        }
        Result result = of(exporter.refusal(pr, file));
        if (result.status() != Status.UNAVAILABLE && unchanged(file, hash)) {
            synchronized (cache) {
                cache.put(key, result);
            }
        }
        return result;
    }

    private boolean unchanged(Path file, String hash) {
        try {
            return sha256(reader.read(file)).equals(hash);
        } catch (IOException e) {
            return false;
        }
    }

    static Result of(Optional<ExportResult> refusal) {
        if (refusal.isEmpty()) {
            return new Result(Status.PASSED, List.of());
        }
        return switch (refusal.get()) {
            case ExportResult.ReadOnly readOnly ->
                new Result(
                        Status.FAILED,
                        readOnly.errors().stream().map(ReviewFileLint::line).toList());
            case ExportResult.Refused refused -> new Result(Status.UNAVAILABLE, refused.reasons());
            default -> new Result(Status.UNAVAILABLE, List.of("The review file can't take an export"));
        };
    }

    /** {@code R022 line 3: message}, or without the line when the linter gave none. */
    static String line(LintViolation violation) {
        return violation.ruleId()
                + violation.line().map(line -> " line " + line).orElse("")
                + ": "
                + violation.message();
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
