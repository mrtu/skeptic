package dev.joao.skeptic.app.api.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobQueue;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * {@code POST /api/jobs} never starts an explanation (AI-9): an {@code EXPLAIN} costs money and runs only on a request
 * its own API binds to its job, so here it is refused with 400 {@code EXPLAIN_VIA_PR_API} and nothing is queued,
 * whatever its params name.
 */
@SpringBootTest(properties = GateHandlerConfig.NO_GH)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(GateHandlerConfig.class)
class JobsExplainRefusalTest {

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JobQueue queue;

    @Test
    void anExplainJobIsRefusedAndNothingIsQueued() {
        Api api = new Api(mvc);

        for (String params : new String[] {"", ",\"params\":{\"request\":\"01JF5Q7A0000000000000REQ01\"}"}) {
            Api.Response response =
                    api.post("/api/jobs", "/api/jobs", "{\"type\":\"EXPLAIN\",\"pr\":101" + params + "}");

            assertThat(response.status()).as(response.body()).isEqualTo(400);
            assertThat(response.json().get("code").asString()).isEqualTo(JobsController.EXPLAIN_VIA_PR_API);
        }
        assertThat(queue.list(JobFilter.forPr(101)).stream().filter(j -> j.type() == JobType.EXPLAIN))
                .isEmpty();
    }
}
