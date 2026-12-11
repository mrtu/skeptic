package dev.joao.skeptic.app.api.jobs;

import dev.joao.skeptic.jobs.Enqueued;
import java.util.Optional;

/**
 * Enqueues an {@code ASK} posted to {@code POST /api/jobs} with the limits a thread's Send meets (THR §2.1, contract
 * {@code NewJob.params}): {@code AskRequests}. Refusals are problems with their codes.
 */
@FunctionalInterface
public interface AskSubmitter {
    /**
     * Enqueues the reply, or answers its refusal as a problem.
     *
     * @param pr the request's PR, required
     * @param head the request's head, else the PR's latest synced head
     * @param params the request's params as JSON
     */
    Enqueued submit(Optional<Integer> pr, Optional<String> head, String params);
}
