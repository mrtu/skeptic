package dev.joao.skeptic.mcp.internal.read.handlers;

import java.util.Locale;
import java.util.Set;

/**
 * Reads a CI check's status as sync stored it. {@code pr_context.sh} upper-cases {@code conclusion // state //
 * "PENDING"} from GitHub's status check rollup, so a value is either a check run conclusion ({@code SUCCESS},
 * {@code FAILURE}, ...), a commit status state ({@code ERROR}, {@code EXPECTED}, ...) or {@code PENDING}. Case is
 * ignored (wave 2a review, MCP-1 M5).
 */
enum CiStatus {
    PASSING,
    FAILING,
    PENDING,
    OTHER;

    private static final Set<String> PASS = Set.of("SUCCESS");
    private static final Set<String> FAIL =
            Set.of("FAILURE", "ERROR", "TIMED_OUT", "CANCELLED", "ACTION_REQUIRED", "STARTUP_FAILURE");
    private static final Set<String> WAIT =
            Set.of("PENDING", "EXPECTED", "QUEUED", "IN_PROGRESS", "WAITING", "REQUESTED");

    static CiStatus of(String status) {
        String s = normalise(status);
        if (PASS.contains(s)) {
            return PASSING;
        }
        if (FAIL.contains(s)) {
            return FAILING;
        }
        if (WAIT.contains(s)) {
            return PENDING;
        }
        return OTHER;
    }

    /** GitHub's check run {@code status}: {@code completed} once a conclusion exists, else the lower-cased state. */
    static String runStatus(String status) {
        return of(status) == PENDING ? normalise(status).toLowerCase(Locale.ROOT) : "completed";
    }

    /** GitHub's check run {@code conclusion}, lower-cased, or empty while the check has not completed. */
    static String conclusion(String status) {
        return of(status) == PENDING ? "" : normalise(status).toLowerCase(Locale.ROOT);
    }

    private static String normalise(String status) {
        return status.strip().toUpperCase(Locale.ROOT);
    }
}
