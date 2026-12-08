package dev.joao.skeptic.findings.export;

/**
 * Whether the linter accepts the {@code human pass} log entry an export writes (wave M2b review, W-1). The user's
 * {@code review_lint.py} accepts it only once skill edit 2 (SKL-2) lands: until then every export would fail the lint,
 * so the app gates edits and exports on this probe, and a review runs with the edits left pending.
 *
 * <p>{@code FindingsModule.linterProbe(lint, script)} lints a tiny review file with one {@code human pass} entry,
 * written by the same editor an export uses, once per content of the script: the result is cached by the script's
 * SHA-256, so an edited script is probed again on the next call and an unchanged one never. A probe that could not
 * decide ({@link Support#UNKNOWN}) is not cached.
 */
@FunctionalInterface
public interface LinterProbe {

    /** What the probe learnt. */
    enum Support {
        /** The linter passed the {@code human pass} file: exports can run. */
        ACCEPTED,
        /** The linter failed the {@code human pass} file and passed the same file without that entry. */
        REJECTED,
        /** The linter could not run, the script could not be read, or it failed the probe's file without the entry. */
        UNKNOWN
    }

    /**
     * The probe's answer for one content of the script.
     *
     * @param detail why, for the user: the lint errors of a rejection, or what went wrong
     * @param scriptSha256 the SHA-256 of the script probed, empty when it could not be read
     */
    record HumanPass(Support support, String detail, String scriptSha256) {
        public boolean accepted() {
            return support == Support.ACCEPTED;
        }
    }

    /** The probe's answer, cached by the script's hash. Never throws for a linter failure. */
    HumanPass humanPass();

    /** A probe that always accepts: for tests, and for a lint that is known to accept the kind. */
    static LinterProbe accepting() {
        return () -> new HumanPass(Support.ACCEPTED, "accepted without a probe", "");
    }
}
