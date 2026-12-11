package dev.joao.skeptic.workflows.history;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.testing.AllowUnattributedEvents;
import dev.joao.skeptic.findings.testing.History;
import dev.joao.skeptic.store.TestDatabase;
import dev.joao.skeptic.workflows.WorkflowsModule;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ConditionEvaluationResult;
import org.junit.jupiter.api.extension.ExecutionCondition;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.platform.engine.TestExecutionResult;
import org.junit.platform.engine.discovery.DiscoverySelectors;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestIdentifier;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;

/**
 * {@code NoUnattributedEvents} guards the workflows suite (THR-1's request, done in THR-4): a workflows test that
 * changes a finding outside any recorded operation fails, by the suite's own configuration
 * ({@code junit-platform.properties} and the findings test fixtures), with nothing set by the launch.
 */
@AllowUnattributedEvents("runs the control, whose database it would otherwise read")
class WorkflowsHistoryGuardTest {
    private static final String LAUNCHED = "skeptic.workflows-history-control";

    @Test
    void aRawChangeToAFindingFailsAWorkflowsTestAndASeededOnePasses() {
        Map<String, TestExecutionResult> results = new ConcurrentHashMap<>();
        Launcher launcher = LauncherFactory.create();
        launcher.execute(
                LauncherDiscoveryRequestBuilder.request()
                        .selectors(DiscoverySelectors.selectClass(Controls.class))
                        .configurationParameter(LAUNCHED, "true")
                        .build(),
                new TestExecutionListener() {
                    @Override
                    public void executionFinished(TestIdentifier id, TestExecutionResult result) {
                        if (id.isTest()) {
                            results.put(id.getDisplayName(), result);
                        }
                    }
                });

        assertThat(results).containsOnlyKeys("rawInsert()", "seededInsert()");
        assertThat(results.get("rawInsert()")).satisfies(r -> {
            assertThat(r.getStatus()).isEqualTo(TestExecutionResult.Status.FAILED);
            assertThat(r.getThrowable())
                    .hasValueSatisfying(t -> assertThat(t).hasMessageContaining("INSERT on finding in no scope"));
        });
        assertThat(results.get("seededInsert()").getStatus()).isEqualTo(TestExecutionResult.Status.SUCCESSFUL);
    }

    /** Runs only when launched by the test above. */
    static final class OnlyWhenLaunched implements ExecutionCondition {
        @Override
        public ConditionEvaluationResult evaluateExecutionCondition(ExtensionContext context) {
            return context.getConfigurationParameter(LAUNCHED).isPresent()
                    ? ConditionEvaluationResult.enabled("launched as the control")
                    : ConditionEvaluationResult.disabled("run only by WorkflowsHistoryGuardTest");
        }
    }

    @ExtendWith(OnlyWhenLaunched.class)
    static final class Controls {
        private static final String INSERT = """
                INSERT INTO finding (key, pr_number, letter, current_severity, title, origin, status)
                VALUES ('01J00000000000000000000001', 1, 'W', 'WARNING', 'row', 'HUMAN', 'DRAFT')
                """;

        @Test
        void rawInsert() {
            try (TestDatabase db = TestDatabase.create(WorkflowsModule.SCHEMA, FindingsModule.SCHEMA)) {
                db.jdbc().sql(INSERT).update();
            }
        }

        @Test
        void seededInsert() {
            try (TestDatabase db = TestDatabase.create(WorkflowsModule.SCHEMA, FindingsModule.SCHEMA)) {
                History.seed(db.dataSource(), jdbc -> jdbc.sql(INSERT).update());
            }
        }
    }
}
