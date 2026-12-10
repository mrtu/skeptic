package dev.joao.skeptic.app.api.drafts;

import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.snapshot;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.findings.WorkspaceProblems;
import dev.joao.skeptic.app.api.jobs.Api;
import dev.joao.skeptic.app.api.jobs.GateHandlerConfig;
import dev.joao.skeptic.app.api.prs.WorkspaceFixture;
import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.findings.draft.ReviewDrafts;
import java.lang.reflect.Proxy;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

/**
 * Wave UXb review, UX5-6: a draft whose PR diff git can't give answers the workspace's {@code DIFF_UNAVAILABLE} 503,
 * not a bare 500, and no test pinned it (the handler removed, every test stayed green). The draft store here fails as
 * git does for a diff over 16 MiB or one that timed out.
 */
@SpringBootTest(properties = GateHandlerConfig.NO_GH)
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import({WorkspaceFixture.Beans.class, DraftsDiffUnavailableTest.Failing.class})
class DraftsDiffUnavailableTest {

    /** A draft store whose every call fails as a diff git can't give. */
    @TestConfiguration(proxyBeanMethods = false)
    static class Failing {
        @Bean
        @Primary
        ReviewDrafts failingDrafts() {
            return (ReviewDrafts) Proxy.newProxyInstance(
                    ReviewDrafts.class.getClassLoader(), new Class<?>[] {ReviewDrafts.class}, (proxy, method, args) -> {
                        if (method.getDeclaringClass() == Object.class) {
                            return switch (method.getName()) {
                                case "hashCode" -> System.identityHashCode(proxy);
                                case "equals" -> proxy == args[0];
                                default -> "failing drafts";
                            };
                        }
                        throw new InfrastructureException("git diff of the PR is over 16 MiB");
                    });
        }
    }

    @Autowired
    MockMvcTester mvc;

    @Autowired
    PrSnapshots snapshots;

    @Test
    void aDraftWhoseDiffGitCannotGiveIsA503() {
        snapshots.save(snapshot(7951, "head", Instant.parse("2026-12-01T10:00:00Z")));
        Api api = new Api(mvc);

        Api.Response read = api.get("/api/prs/{n}/draft", "/api/prs/7951/draft");
        Api.Response regenerated =
                api.post("/api/prs/{n}/draft/regenerate", "/api/prs/7951/draft/regenerate", "{\"version\":0}");

        for (Api.Response response : java.util.List.of(read, regenerated)) {
            assertThat(response.status()).as(response.body()).isEqualTo(503);
            assertThat(response.json().get("code").asString()).isEqualTo(WorkspaceProblems.DIFF_UNAVAILABLE);
            assertThat(response.json().get("errors").get(0).asString()).contains("over 16 MiB");
        }
    }
}
