package dev.joao.skeptic.spike.s3.auth;

/**
 * ThreadLocal holder for the current job context.
 * Set by the auth filter, accessed by tool handlers.
 */
public class JobContextHolder {

    private static final ThreadLocal<JobContext> context = new ThreadLocal<>();

    public static void set(JobContext ctx) {
        context.set(ctx);
    }

    public static JobContext get() {
        JobContext ctx = context.get();
        if (ctx == null) {
            throw new IllegalStateException("No job context available - authentication required");
        }
        return ctx;
    }

    public static void clear() {
        context.remove();
    }
}
