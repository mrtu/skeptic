package dev.joao.skeptic.core.pr;

import java.util.List;

/**
 * A CI check from the PR snapshot.
 *
 * @param name check name
 * @param status check status (e.g. success, failure, pending)
 * @param failingJobs names of failing jobs, if any
 * @param logExcerpts excerpts from failing job logs, recorded at sync
 */
public record CiCheck(String name, String status, List<String> failingJobs, List<String> logExcerpts) {
    public CiCheck {
        failingJobs = List.copyOf(failingJobs);
        logExcerpts = List.copyOf(logExcerpts);
    }
}
