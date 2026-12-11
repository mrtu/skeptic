package dev.joao.skeptic.findings.export;

import java.time.Duration;

/**
 * Whether the user's linter accepts a closed finding id coming back into the Findings section (finding-threads §3.3,
 * THR-2): a reopen under the same id needs it, else the finding is added again with a new id. The same shape as
 * {@link LinterProbe}: {@code FindingsModule.reopenProbe(lint, skillDir, clock, executor)} lints a probe file once per
 * content of the skill's {@code scripts/} directory, on the executor, and answers in a {@link LinterProbe.HumanPass}
 * whose {@code ACCEPTED} means "a reopened id lints".
 */
@FunctionalInterface
public interface ReopenProbe {

    /** The probe's answer now, without waiting for the linter. */
    LinterProbe.HumanPass sameId();

    /** The probe's answer, waiting up to {@code wait} for a probe that runs: for a job, which can wait. */
    default LinterProbe.HumanPass sameId(Duration wait) {
        return sameId();
    }

    /** A probe that always accepts: for tests, and for a lint known to accept a reopened id. */
    static ReopenProbe accepting() {
        return () -> new LinterProbe.HumanPass(LinterProbe.Support.ACCEPTED, "accepted without a probe", "");
    }

    /**
     * A probe that always refuses: the default where no linter is wired, so a reopen is offered with a new id rather
     * than exported to fail the lint.
     */
    static ReopenProbe refusing() {
        return () -> new LinterProbe.HumanPass(
                LinterProbe.Support.REJECTED, "no linter was probed for a reopened id, so a reopen takes a new id", "");
    }
}
