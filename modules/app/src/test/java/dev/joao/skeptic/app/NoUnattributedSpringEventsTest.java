package dev.joao.skeptic.app;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.findings.testing.AllowUnattributedEvents;
import dev.joao.skeptic.findings.testing.History;
import dev.joao.skeptic.findings.testing.NoUnattributedEvents;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.ParameterContext;
import org.junit.jupiter.api.extension.ParameterResolver;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

/**
 * {@link NoUnattributedEvents} guards the app suite through the Spring context's {@link DataSource} (THR review T5-1):
 * a change to a finding no operation claimed, made on the context's database, is found after the test. The check is
 * asserted by hand, so the class is exempt from the automatic one, and its context is closed after it.
 */
@SpringBootTest(properties = dev.joao.skeptic.app.api.jobs.GateHandlerConfig.NO_GH)
@ActiveProfiles("test")
@DirtiesContext
@ExtendWith(NoUnattributedSpringEventsTest.Context.class)
@AllowUnattributedEvents("asserts the Spring check by hand, on a change it makes outside any scope")
class NoUnattributedSpringEventsTest {
    private static final String KEY = "01JF0000000000000000000T51";

    @Autowired
    DataSource dataSource;

    @Test
    void aRawInsertOnTheContextsDatabaseIsFound(ExtensionContext context) {
        JdbcClient.create(dataSource).sql("""
                        INSERT INTO finding (key, pr_number, file_id, letter, current_severity, title, origin, status)
                        VALUES (?, 951, '951-W1', 'W', 'WARNING', 'Raw', 'FILE_ONLY', 'OPEN')
                        """).param(KEY).update();

        assertThat(NoUnattributedEvents.springProblems(context))
                .singleElement()
                .asString()
                .contains("1 INSERT on finding in no scope");
    }

    @Test
    void aSeededChangeIsNotFound(ExtensionContext context) {
        History.seed(dataSource, rows -> rows.sql("""
                        INSERT INTO finding (key, pr_number, file_id, letter, current_severity, title, origin, status)
                        VALUES ('01JF0000000000000000000T52', 952, '952-W1', 'W', 'WARNING', 'Seeded', 'FILE_ONLY',
                            'OPEN')
                        """).update());

        assertThat(NoUnattributedEvents.springProblems(context)).isEmpty();
    }

    /** Gives a test method its {@link ExtensionContext}, the one the extension stored what it saw before in. */
    static final class Context implements ParameterResolver {
        @Override
        public boolean supportsParameter(ParameterContext parameter, ExtensionContext extension) {
            return parameter.getParameter().getType() == ExtensionContext.class;
        }

        @Override
        public Object resolveParameter(ParameterContext parameter, ExtensionContext extension) {
            return extension;
        }
    }
}
