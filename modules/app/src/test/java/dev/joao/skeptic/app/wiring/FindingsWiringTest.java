package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.SubmissionSink;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.ActiveProfiles;

/**
 * FIX-6 follow-up: the findings store is one object with two ports, and the context has exactly one bean of each
 * port, both over the same store. Before, the store bean was both, and {@code ReviewWiring} hid the second
 * {@code FindingQuery} with a bean post-processor while two {@code SubmissionSink} beans remained.
 */
@SpringBootTest
@ActiveProfiles("test")
class FindingsWiringTest {

    @Autowired
    ApplicationContext context;

    @Test
    void oneBeanPerPortOverOneStore() {
        assertThat(context.getBeanNamesForType(FindingQuery.class)).containsExactly("findingQuery");
        assertThat(context.getBeanNamesForType(SubmissionSink.class)).containsExactly("submissionSink");

        SubmissionSink sink = context.getBean(SubmissionSink.class);
        FindingQuery query = context.getBean(FindingQuery.class);
        assertThat(sink).isNotInstanceOf(FindingQuery.class);
        assertThat(query).isNotInstanceOf(SubmissionSink.class);
        assertThat(((FindingsWiring.SubmissionsOnly) sink).delegate())
                .isSameAs(((FindingsWiring.QueryOnly) query).delegate());
    }
}
