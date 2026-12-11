package dev.joao.skeptic.workflows.ask;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.workflows.internal.ask.AskRunRepository;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;

/** Reads the {@code ask_run} rows (THR-4): one per {@code ASK} job that pinned its head. */
public interface AskRuns {
    /** The job's run, if it got that far. */
    Optional<AskRun> find(JobId job);

    /** The finding's runs, newest first. */
    List<AskRun> of(FindingKey finding);

    /** The SQLite implementation over {@code skeptic.db}. */
    static AskRuns sqlite(DataSource dataSource) {
        return new AskRunRepository(dataSource);
    }

    /**
     * One agent's turn on a finding.
     *
     * @param message the user's thread message it answered
     * @param head the PR head it pinned, which its cost is charged to
     * @param budgetUsd the {@code --max-budget-usd} its call was given
     * @param status how it ended, {@code RUNNING} while it runs
     * @param reasonCode why it ended other than {@code SUCCEEDED}, such as {@code NO_REPLY}
     * @param reply the agent's thread message, when it replied
     * @param systemMessage Skeptic's thread message saying how it ended, when it did not end with a reply alone
     */
    record AskRun(
            JobId job,
            PrNumber pr,
            FindingKey finding,
            String message,
            CommitSha head,
            CommitSha mergeBase,
            Path runDirectory,
            Optional<String> sessionId,
            String model,
            String effort,
            BigDecimal budgetUsd,
            double costUsd,
            int tokensIn,
            int tokensOut,
            int turns,
            JobStatus status,
            Optional<String> reasonCode,
            Optional<String> reason,
            Optional<String> reply,
            Optional<String> systemMessage,
            Instant startedAt,
            Optional<Instant> finishedAt) {}
}
