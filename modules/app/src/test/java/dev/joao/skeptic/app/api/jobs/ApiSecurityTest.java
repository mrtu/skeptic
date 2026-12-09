package dev.joao.skeptic.app.api.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.security.SessionTokenFilter;
import dev.joao.skeptic.jobs.JobFilter;
import dev.joao.skeptic.jobs.JobQueue;
import java.util.List;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MockMvcTester.MockMvcRequestBuilder;

/** The loopback and session token filters (APP-1) guard every jobs and PR endpoint. */
@SpringBootTest(properties = GateHandlerConfig.NO_GH)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(GateHandlerConfig.class)
class ApiSecurityTest {

    private static final String JOB = "01ARZ3NDEKTSV4RRFFQ69G5FAV";
    private static final List<String> READS =
            List.of("/api/jobs", "/api/jobs/" + JOB, "/api/jobs/" + JOB + "/events", "/api/prs", "/api/prs/1");
    private static final List<String> WRITES = List.of(
            "/api/jobs",
            "/api/jobs/" + JOB + "/cancel",
            "/api/jobs/" + JOB + "/resume",
            "/api/jobs/" + JOB + "/dismiss");
    private static final String NEW_JOB = "{\"type\":\"SYNC\",\"pr\":4001}";

    @Autowired
    MockMvcTester mvc;

    @Autowired
    JobQueue queue;

    @Test
    void readsFromAnotherHostOrSiteAreForbidden() {
        for (String uri : READS) {
            assertThat(status(mvc.get().uri(uri).header("Host", "evil.example:7779")))
                    .as("Host %s", uri)
                    .isEqualTo(403);
            assertThat(status(mvc.get()
                            .uri(uri)
                            .header("Host", "127.0.0.1:7779")
                            .header("Origin", "https://evil.example")))
                    .as("Origin %s", uri)
                    .isEqualTo(403);
            assertThat(status(
                            mvc.get().uri(uri).header("Host", "127.0.0.1:7779").header("Sec-Fetch-Site", "cross-site")))
                    .as("Sec-Fetch-Site %s", uri)
                    .isEqualTo(403);
            // The same request from this machine gets past the filters (200 or the endpoint's own 404)
            assertThat(status(mvc.get().uri(uri).header("Host", "127.0.0.1:7779")))
                    .as("loopback %s", uri)
                    .isIn(200, 404);
        }
    }

    @Test
    void writesNeedTheSessionTokenAndALoopbackHost() {
        for (String uri : WRITES) {
            assertThat(status(post(uri, b -> b.header("Host", "127.0.0.1:7779"))))
                    .as("no token %s", uri)
                    .isEqualTo(403);
            assertThat(status(post(
                            uri, b -> b.header("Host", "127.0.0.1:7779").header(SessionTokenFilter.HEADER, "wrong"))))
                    .as("wrong token %s", uri)
                    .isEqualTo(403);
            assertThat(status(post(
                            uri,
                            b -> b.header("Host", "evil.example")
                                    .header(SessionTokenFilter.HEADER, SessionTokenFilter.getSessionToken()))))
                    .as("foreign host %s", uri)
                    .isEqualTo(403);
            assertThat(status(post(
                            uri,
                            b -> b.header("Host", "127.0.0.1:7779")
                                    .header("Origin", "https://evil.example")
                                    .header(SessionTokenFilter.HEADER, SessionTokenFilter.getSessionToken()))))
                    .as("foreign origin %s", uri)
                    .isEqualTo(403);
        }
        assertThat(queue.list(JobFilter.forPr(4001)))
                .as("no refused request enqueued a job")
                .isEmpty();

        // With the token, from loopback, the same enqueue goes through
        assertThat(status(post(
                        "/api/jobs",
                        b -> b.header("Host", "127.0.0.1:7779")
                                .header(SessionTokenFilter.HEADER, SessionTokenFilter.getSessionToken()))))
                .isEqualTo(202);
        queue.list(JobFilter.forPr(4001)).forEach(j -> queue.cancel(j.id()));
    }

    private MockMvcRequestBuilder post(String uri, UnaryOperator<MockMvcRequestBuilder> headers) {
        return headers.apply(
                mvc.post().uri(uri).contentType(MediaType.APPLICATION_JSON).content(NEW_JOB));
    }

    private static int status(MockMvcRequestBuilder request) {
        return request.exchange().getResponse().getStatus();
    }
}
