package dev.joao.skeptic.jobs;

/**
 * Thrown by {@link JobQueue#submit} when a job may not be queued at all, as opposed to one that deduplicates onto a
 * live job: a fourth {@code ASK} on one PR, or a second on one finding (finding-threads §1, §2.1). Nothing is stored.
 * {@link #code()} is the problem code the API answers with.
 */
public final class JobRefusedException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    private final String code;

    public JobRefusedException(String code, String message) {
        super(message);
        this.code = code;
    }

    /** {@link JobQueue#ASK_RUNNING} or {@link JobQueue#ASK_QUEUE_FULL}. */
    public String code() {
        return code;
    }
}
