package dev.joao.skeptic.app.wiring;

import dev.joao.skeptic.app.wiring.StoreWiring.MigratedSchema;
import dev.joao.skeptic.core.finding.DispositionSubmission;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.finding.HintSubmission;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.finding.SubmissionResult;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.findings.FindingCounts;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.store.ModuleSchema;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The findings store in {@code skeptic.db}, as its two ports: submissions (MCP, WF-2) and queries. One object
 * implements both, so each bean is a view that is only its port: the context has exactly one {@link FindingQuery}
 * and one {@link SubmissionSink}, and nothing has to choose between them by bean name.
 */
@Configuration(proxyBeanMethods = false)
public class FindingsWiring {

    @Bean
    ModuleSchema findingsSchema() {
        return FindingsModule.SCHEMA;
    }

    @Bean
    Stores findingsStores(
            DataSource dataSource, GitObjects git, DiffSource diffs, UlidGenerator ids, MigratedSchema migrated) {
        // The store itself is no bean: the context sees it only through the two views
        FindingsModule.Store store = FindingsModule.store(dataSource, git, diffs, ids);
        return new Stores(new SubmissionsOnly(store.submissions()), new QueryOnly(store.query()));
    }

    @Bean
    SubmissionSink submissionSink(Stores stores) {
        return stores.submissions();
    }

    @Bean
    FindingQuery findingQuery(Stores stores) {
        return stores.query();
    }

    /** The store's finding counts, one grouped query, for the queue (wave UXb review, U7-6). */
    @Bean
    FindingCounts findingCounts(DataSource dataSource, MigratedSchema migrated) {
        return FindingsModule.findingCounts(dataSource);
    }

    /** The two views of the one store, so both beans share it. */
    record Stores(SubmissionsOnly submissions, QueryOnly query) {}

    /** A {@link SubmissionSink} and nothing else. */
    record SubmissionsOnly(SubmissionSink delegate) implements SubmissionSink {
        @Override
        public SubmissionResult submitFinding(ReviewScope scope, FindingSubmission submission) {
            return delegate.submitFinding(scope, submission);
        }

        @Override
        public SubmissionResult submitDisposition(ReviewScope scope, DispositionSubmission submission) {
            return delegate.submitDisposition(scope, submission);
        }

        @Override
        public SubmissionResult submitHint(ReviewScope scope, HintSubmission submission) {
            return delegate.submitHint(scope, submission);
        }

        @Override
        public int discardDrafts(JobId job) {
            return delegate.discardDrafts(job);
        }
    }

    /** A {@link FindingQuery} and nothing else. */
    record QueryOnly(FindingQuery delegate) implements FindingQuery {
        @Override
        public List<FindingView> findings(PrNumber pr) {
            return delegate.findings(pr);
        }

        @Override
        public Optional<FindingView> finding(FindingKey key) {
            return delegate.finding(key);
        }

        @Override
        public List<FindingSubmission> submissions(JobId job) {
            return delegate.submissions(job);
        }

        @Override
        public Map<FindingFileId, FindingView> pendingDecisions(PrNumber pr) {
            return delegate.pendingDecisions(pr);
        }

        @Override
        public Map<FindingFileId, Disposition> latestDispositions(PrNumber pr) {
            return delegate.latestDispositions(pr);
        }
    }
}
