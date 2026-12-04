package dev.joao.skeptic.jobs;

/** Job priorities (DESIGN §5.3). Lower values run first. */
public enum JobPriority {
    USER(1),
    POLLER(2),
    NIGHTLY(3);

    private final int value;

    JobPriority(int value) {
        this.value = value;
    }

    public int value() {
        return value;
    }

    public static JobPriority fromValue(int value) {
        return switch (value) {
            case 1 -> USER;
            case 2 -> POLLER;
            case 3 -> NIGHTLY;
            default -> throw new IllegalArgumentException("Invalid priority: " + value);
        };
    }
}
