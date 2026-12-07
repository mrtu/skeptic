package dev.joao.skeptic.workflows.review;

import dev.joao.skeptic.core.finding.DispositionSubmission;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.HintSubmission;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.finding.SubmissionResult;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.workflows.internal.review.ReviewRunRepository;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.jspecify.annotations.Nullable;

/**
 * The {@link SubmissionSink} the MCP tools write to, wrapped so each accepted {@code submit_finding} is also recorded
 * against its job. Reconcile merges the review file with exactly the findings its own job submitted (DESIGN §7.7
 * step 5), which the findings store can't list by job.
 *
 * <p>The data source is looked up on first use, so the wrapper can be made before the database is migrated.
 */
public final class ReviewSubmissions implements SubmissionSink {
    private final SubmissionSink delegate;
    private final Supplier<DataSource> dataSource;
    private volatile @Nullable ReviewRunRepository repository;

    private ReviewSubmissions(SubmissionSink delegate, Supplier<DataSource> dataSource) {
        this.delegate = delegate;
        this.dataSource = dataSource;
    }

    /** Wraps {@code delegate}. Accepted findings are recorded in {@code review_submission}. */
    public static ReviewSubmissions recording(SubmissionSink delegate, Supplier<DataSource> dataSource) {
        return new ReviewSubmissions(delegate, dataSource);
    }

    @Override
    public SubmissionResult submitFinding(ReviewScope scope, FindingSubmission submission) {
        SubmissionResult result = delegate.submitFinding(scope, submission);
        if (result instanceof SubmissionResult.Accepted) {
            repository().recordSubmission(scope.job(), submission);
        }
        return result;
    }

    @Override
    public SubmissionResult submitDisposition(ReviewScope scope, DispositionSubmission submission) {
        return delegate.submitDisposition(scope, submission);
    }

    @Override
    public SubmissionResult submitHint(ReviewScope scope, HintSubmission submission) {
        return delegate.submitHint(scope, submission);
    }

    private ReviewRunRepository repository() {
        ReviewRunRepository current = repository;
        if (current == null) {
            synchronized (this) {
                current = repository;
                if (current == null) {
                    current = new ReviewRunRepository(dataSource.get());
                    repository = current;
                }
            }
        }
        return current;
    }
}
