package dev.joao.skeptic.app.wiring;

import dev.joao.skeptic.app.wiring.StoreWiring.MigratedSchema;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.store.ModuleSchema;
import javax.sql.DataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The findings store in {@code skeptic.db}, as its two ports: submissions (MCP, WF-2) and queries. */
@Configuration(proxyBeanMethods = false)
public class FindingsWiring {

    @Bean
    ModuleSchema findingsSchema() {
        return FindingsModule.SCHEMA;
    }

    @Bean
    FindingsModule.Store findingsStore(
            DataSource dataSource, GitObjects git, DiffSource diffs, UlidGenerator ids, MigratedSchema migrated) {
        return FindingsModule.store(dataSource, git, diffs, ids);
    }

    @Bean
    SubmissionSink submissionSink(FindingsModule.Store store) {
        return store.submissions();
    }

    @Bean
    FindingQuery findingQuery(FindingsModule.Store store) {
        return store.query();
    }
}
