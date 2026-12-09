package dev.joao.skeptic.findings.export;

import java.time.Duration;
import java.util.List;

/**
 * Whether the linter accepts the {@code human pass} log entry an export writes (wave M2b review, W-1). The user's
 * {@code review_lint.py} accepts it only once skill edit 2 (SKL-2) lands: until then every export would fail the lint,
 * so the app gates edits and exports on this probe, and a review runs with the edits left pending.
 *
 * <p>{@code FindingsModule.linterProbe(lint, skillDir, clock, executor)} lints a tiny review file with one
 * {@code human pass} entry, written by the same editor an export uses, once per content of the skill's
 * {@code scripts/} directory (F13-4): the result is cached by the hash of every file there, so an edited linter, or a
 * file it imports, is probed again and an unchanged one never. The probe runs on the executor, never on the caller's
 * thread and never under the probe's lock: {@link #humanPass()} answers at once with the last answer for the scripts
 * as they are, or {@link Support#UNKNOWN} while the first probe of them runs. An {@code UNKNOWN} answer is kept for a
 * minute before the linter is probed again.
 */
@FunctionalInterface
public interface LinterProbe {

    /** What the probe learnt. */
    enum Support {
        /** The linter passed the {@code human pass} file: exports can run. */
        ACCEPTED,
        /** The linter failed the {@code human pass} file and passed the same file without that entry. */
        REJECTED,
        /**
         * The linter could not run, the script could not be read, it failed the probe's file without the entry, or it
         * is being probed.
         */
        UNKNOWN
    }

    /**
     * The probe's answer for one content of the scripts.
     *
     * @param detail why, for the user: the lint errors of a rejection, or what went wrong
     * @param scriptSha256 the hash the answer is cached by: of the skill's {@code scripts/} directory, or of the one
     *     script for the probe of {@code FindingsModule.linterProbe(lint, script)}. Empty when nothing could be read
     * @param errors the lint errors of a rejection, as {@code <rule>: <message>}, for the gate to show (F13-4). Empty
     *     otherwise
     */
    record HumanPass(Support support, String detail, String scriptSha256, List<String> errors) {
        public HumanPass {
            errors = List.copyOf(errors);
        }

        /** An answer with no lint errors. */
        public HumanPass(Support support, String detail, String scriptSha256) {
            this(support, detail, scriptSha256, List.of());
        }

        public boolean accepted() {
            return support == Support.ACCEPTED;
        }
    }

    /** The probe's answer now, without waiting for the linter. Never throws for a linter failure. */
    HumanPass humanPass();

    /**
     * The probe's answer, waiting up to {@code wait} for a probe that runs: for a job, which can wait, where a request
     * cannot. A probe that answers at once ignores the wait.
     */
    default HumanPass humanPass(Duration wait) {
        return humanPass();
    }

    /** A probe that always accepts: for tests, and for a lint that is known to accept the kind. */
    static LinterProbe accepting() {
        return () -> new HumanPass(Support.ACCEPTED, "accepted without a probe", "");
    }
}
