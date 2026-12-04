package dev.joao.skeptic.ai.internal.replay;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Verifies that the allow-list validator in the ai module accepts every "allowed" case and refuses every "refused"
 * case from contracts/replay-cases.json (shared fixture for AI-1 and CLI-1).
 *
 * <p>This mirrors CLI-1's conformance test to ensure the two allow lists stay in sync.
 */
final class AllowListConformanceTest {

    @Test
    void acceptsAllAllowedCases() throws Exception {
        var cases = cases("allowed");
        int allowedCount = cases.size();
        // Counts come from the shared file, so new cases are picked up without editing this test
        assertThat(allowedCount).as("allowed cases count").isPositive();

        List<String> failures = new ArrayList<>();
        for (var c : cases) {
            validate(c.cli(), c.argv())
                    .ifPresent(error -> failures.add("ALLOWED case was refused: " + c + " -> " + error));
        }
        assertThat(failures).isEmpty();
    }

    @Test
    void refusesAllRefusedCases() throws Exception {
        var cases = cases("refused");
        int refusedCount = cases.size();
        assertThat(refusedCount).as("refused cases count").isPositive();

        List<String> failures = new ArrayList<>();
        for (var c : cases) {
            if (validate(c.cli(), c.argv()).isEmpty()) {
                failures.add("REFUSED case was allowed: " + c);
            }
        }
        assertThat(failures).isEmpty();
    }

    private static List<TestCase> cases(String section) throws Exception {
        JsonNode root = new ObjectMapper().readTree(Files.readString(findReplayCasesFile()));
        JsonNode array = root.get(section);
        assertThat(array).as(section).isNotNull();
        List<TestCase> cases = new ArrayList<>();
        for (JsonNode node : array) {
            // Every entry must parse, so a malformed case fails instead of being skipped
            assertThat(node.has("cli") && node.has("argv")).as(node.toString()).isTrue();
            List<String> argv = new ArrayList<>();
            node.get("argv").forEach(a -> argv.add(a.asString()));
            String reason = node.has("reason") ? node.get("reason").asString() : "no reason given";
            cases.add(new TestCase(node.get("cli").asString(), argv, reason));
        }
        assertThat(cases).hasSize(array.size());
        return cases;
    }

    private static Optional<String> validate(String cli, List<String> argv) {
        return switch (cli) {
            case "gh" -> AllowListValidator.validateGh(argv);
            case "linear" -> AllowListValidator.validateLinear(argv);
            default -> Optional.of("unknown CLI: " + cli);
        };
    }

    private static Path findReplayCasesFile() {
        Path current = Path.of(".").toAbsolutePath().normalize();
        while (current != null) {
            Path candidate = current.resolve("contracts/replay-cases.json");
            if (Files.exists(candidate)) {
                return candidate;
            }
            current = current.getParent();
        }
        throw new AssertionError("Could not find contracts/replay-cases.json");
    }

    private record TestCase(String cli, List<String> argv, String reason) {}
}
