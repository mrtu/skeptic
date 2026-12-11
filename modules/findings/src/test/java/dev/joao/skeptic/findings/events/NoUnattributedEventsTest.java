package dev.joao.skeptic.findings.events;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.testing.AllowUnattributedEvents;
import dev.joao.skeptic.findings.testing.History;
import dev.joao.skeptic.store.TestDatabase;
import java.util.Map;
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
 * The negative control of {@link dev.joao.skeptic.findings.testing.NoUnattributedEvents}: a test that updates a finding
 * with raw SQL outside any scope fails under it, and the same change in a scope passes. The two run through the
 * launcher, so the extension's failure is asserted rather than suffered.
 */
@AllowUnattributedEvents("runs the negative control, whose database it would otherwise read")
class NoUnattributedEventsTest {
    private static final String LAUNCHED = "skeptic.negative-control";

    @Test
    void aRawUpdateOutsideAnyScopeFailsTheTestAndTheSameUpdateInAScopePasses() {
        Map<String, TestExecutionResult> results = launch("rawUpdate", "updateInAScope");

        assertThat(results.get("rawUpdate()")).satisfies(r -> {
            assertThat(r.getStatus()).isEqualTo(TestExecutionResult.Status.FAILED);
            assertThat(r.getThrowable())
                    .hasValueSatisfying(t -> assertThat(t)
                            .isInstanceOf(AssertionError.class)
                            .hasMessageContaining("UNATTRIBUTED")
                            .hasMessageContaining("UPDATE on finding in no scope"));
        });
        assertThat(results.get("updateInAScope()").getStatus()).isEqualTo(TestExecutionResult.Status.SUCCESSFUL);
    }

    private static Map<String, TestExecutionResult> launch(String... methods) {
        Map<String, TestExecutionResult> results = new java.util.concurrent.ConcurrentHashMap<>();
        Launcher launcher = LauncherFactory.create();
        launcher.execute(
                LauncherDiscoveryRequestBuilder.request()
                        .selectors(DiscoverySelectors.selectClass(Controls.class))
                        .configurationParameter(LAUNCHED, "true")
                        .configurationParameter("junit.jupiter.extensions.autodetection.enabled", "true")
                        .build(),
                new TestExecutionListener() {
                    @Override
                    public void executionFinished(TestIdentifier id, TestExecutionResult result) {
                        if (id.isTest()) {
                            results.put(id.getDisplayName(), result);
                        }
                    }
                });
        assertThat(results)
                .containsOnlyKeys(
                        java.util.Arrays.stream(methods).map(m -> m + "()").toList());
        return results;
    }

    /** Runs only when launched by the test above. */
    static final class OnlyWhenLaunched implements ExecutionCondition {
        @Override
        public ConditionEvaluationResult evaluateExecutionCondition(ExtensionContext context) {
            return context.getConfigurationParameter(LAUNCHED).isPresent()
                    ? ConditionEvaluationResult.enabled("launched as the negative control")
                    : ConditionEvaluationResult.disabled("run only by NoUnattributedEventsTest");
        }
    }

    @ExtendWith(OnlyWhenLaunched.class)
    static final class Controls {
        private static final String KEY = "01J00000000000000000000001";

        private static TestDatabase seeded() {
            TestDatabase db = TestDatabase.create(FindingsModule.SCHEMA);
            History.seed(db.dataSource(), jdbc -> jdbc.sql("""
                            INSERT INTO finding (key, pr_number, letter, current_severity, title, origin, status)
                            VALUES (?, 1, 'W', 'WARNING', 'seeded', 'HUMAN', 'DRAFT')
                            """).param(KEY).update());
            return db;
        }

        @Test
        void rawUpdate() {
            try (TestDatabase db = seeded()) {
                db.jdbc()
                        .sql("UPDATE finding SET title = 'raw' WHERE key = ?")
                        .param(KEY)
                        .update();
            }
        }

        @Test
        void updateInAScope() {
            try (TestDatabase db = seeded()) {
                History.seed(
                        db.dataSource(),
                        jdbc -> jdbc.sql("UPDATE finding SET title = 'scoped' WHERE key = ?")
                                .param(KEY)
                                .update());
            }
        }
    }
}
