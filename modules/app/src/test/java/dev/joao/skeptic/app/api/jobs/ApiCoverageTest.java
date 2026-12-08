package dev.joao.skeptic.app.api.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Which contract operations the app serves. {@code api/implemented-operations.txt} lists them and
 * {@code api/pending-operations.txt} lists the rest of {@code contracts/openapi.yaml}, so the gap is visible: a WP
 * that adds an endpoint moves its line from one file to the other. Every {@code /api} mapping must be in the
 * contract.
 */
@SpringBootTest(properties = GateHandlerConfig.NO_GH)
@ActiveProfiles("test")
class ApiCoverageTest {

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping mappings;

    private final OpenApiContract contract = OpenApiContract.get();

    @Test
    void everyApiMappingIsInTheContract() {
        assertThat(contract.operations()).containsAll(served());
    }

    @Test
    void theImplementedListMatchesWhatIsServed() {
        assertThat(served()).isEqualTo(read("api/implemented-operations.txt"));
    }

    @Test
    void thePendingListIsTheRestOfTheContract() {
        Set<String> pending = new TreeSet<>(contract.operations());
        pending.removeAll(served());
        assertThat(pending).isEqualTo(read("api/pending-operations.txt"));
    }

    @Test
    void app2ServesItsOperations() {
        assertThat(served())
                .contains(
                        "GET /api/jobs",
                        "POST /api/jobs",
                        "GET /api/jobs/{id}",
                        "POST /api/jobs/{id}/cancel",
                        "POST /api/jobs/{id}/resume",
                        "GET /api/jobs/{id}/events",
                        "GET /api/prs",
                        "GET /api/prs/{n}");
    }

    @Test
    void app3ServesTheWorkspace() {
        assertThat(served())
                .contains(
                        "GET /api/prs/{n}/files",
                        "GET /api/prs/{n}/diff",
                        "GET /api/prs/{n}/findings",
                        "GET /api/prs/{n}/hints",
                        "GET /api/prs/{n}/threads",
                        "GET /api/prs/{n}/review-file",
                        "GET /api/prs/{n}/viewed",
                        "PUT /api/prs/{n}/viewed",
                        "GET /api/code/{sha}/file",
                        "POST /api/prs/{n}/findings",
                        "PATCH /api/findings/{key}",
                        "POST /api/prs/{n}/export",
                        "POST /api/edits/{id}/undo");
    }

    private Set<String> served() {
        Set<String> served = new TreeSet<>();
        mappings.getHandlerMethods()
                .keySet()
                .forEach(info -> info.getPatternValues().stream()
                        .filter(p -> p.startsWith("/api/"))
                        .forEach(pattern -> info.getMethodsCondition()
                                .getMethods()
                                .forEach(method -> served.add(method.name() + " " + pattern))));
        return served;
    }

    private static Set<String> read(String resource) {
        try (InputStream in = Objects.requireNonNull(
                ApiCoverageTest.class.getClassLoader().getResourceAsStream(resource), resource)) {
            Set<String> lines = new TreeSet<>();
            new String(in.readAllBytes(), StandardCharsets.UTF_8)
                    .lines()
                    .map(String::strip)
                    .filter(l -> !l.isEmpty() && !l.startsWith("#"))
                    .forEach(lines::add);
            return lines;
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }
}
