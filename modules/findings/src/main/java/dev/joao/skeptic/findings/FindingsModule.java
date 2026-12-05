package dev.joao.skeptic.findings;

import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.findings.internal.FindingMergerImpl;
import dev.joao.skeptic.findings.internal.PromoterImpl;
import dev.joao.skeptic.findings.internal.SqliteFindings;
import dev.joao.skeptic.store.ModuleSchema;
import javax.sql.DataSource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The findings module's schema and the factory for its SQLite store. */
public final class FindingsModule {
    /** Migrates after jobs (10) and workflows (20). */
    public static final ModuleSchema SCHEMA = new ModuleSchema("findings", 30);

    private FindingsModule() {}

    /** One store, seen through its two ports. */
    public record Store(SubmissionSink submissions, FindingQuery query) {}

    /** The SQLite findings store. Anchors are checked against {@code git} and {@code diffs}. */
    public static Store store(DataSource dataSource, GitObjects git, DiffSource diffs, UlidGenerator ids) {
        SqliteFindings findings = new SqliteFindings(
                JdbcClient.create(dataSource),
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)),
                git,
                diffs,
                ids);
        return new Store(findings, findings);
    }

    /** Merges a parsed review file with the job's submissions (DESIGN §7.7, step 5). */
    public static FindingMerger merger(DataSource dataSource, UlidGenerator ids) {
        return new FindingMergerImpl(
                JdbcClient.create(dataSource),
                new TransactionTemplate(new DataSourceTransactionManager(dataSource)),
                ids);
    }

    /** Writes a staged review file over its target only if the target still has the expected bytes (step 6). */
    public static Promoter promoter() {
        return new PromoterImpl();
    }
}
