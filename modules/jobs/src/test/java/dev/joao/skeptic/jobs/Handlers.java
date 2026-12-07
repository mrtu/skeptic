package dev.joao.skeptic.jobs;

import dev.joao.skeptic.core.job.JobId;
import java.time.Duration;
import java.util.concurrent.locks.LockSupport;

/** Small job handlers for queue tests. */
final class Handlers {
    private Handlers() {}

    @FunctionalInterface
    interface Body {
        void run(JobId job, String params, JobContext context) throws Exception;
    }

    static JobHandler ai(Body body) {
        return of(false, body);
    }

    static JobHandler deterministic(Body body) {
        return of(true, body);
    }

    private static JobHandler of(boolean deterministic, Body body) {
        return new JobHandler() {
            @Override
            public void handle(JobId job, String params, JobContext context) throws Exception {
                body.run(job, params, context);
            }

            @Override
            public boolean isDeterministic() {
                return deterministic;
            }
        };
    }

    /** Waits until the context is cancelled. The flag has no callback, so this checks it in a short loop. */
    static void awaitCancel(JobContext context) {
        while (!context.isCancelled()) {
            LockSupport.parkNanos(Duration.ofMillis(5).toNanos());
        }
    }
}
