package dev.joao.skeptic.ai.stream;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Every fake-claude scenario parses with the same parser as real traces, into the real shapes. */
final class FakeClaudeScenariosTest {

    static Stream<Path> scenarios() throws IOException {
        Path dir = scenarioDir();
        List<Path> traces;
        try (Stream<Path> files = Files.list(dir)) {
            traces = files.map(d -> d.resolve("trace.jsonl"))
                    .filter(Files::exists)
                    .sorted()
                    .toList();
        }
        assertThat(traces).hasSizeGreaterThan(10);
        return traces.stream();
    }

    @ParameterizedTest
    @MethodSource("scenarios")
    void parsesIntoRealShapes(Path trace) throws Exception {
        List<StreamEvent> events;
        try (Stream<StreamEvent> stream = StreamParsers.create().parse(trace)) {
            events = stream.toList();
        }

        assertThat(events).noneMatch(e -> e instanceof ParseProblemEvent);
        assertThat(events).noneMatch(e -> e instanceof UnknownEvent);
        SystemInitEvent init = (SystemInitEvent) events.getFirst();
        assertThat(init.mcpServers()).allSatisfy(s -> assertThat(s.status()).isNotEmpty());
        assertThat(init.model()).isNotEmpty();
        assertThat(init.permissionMode()).isNotEmpty();
        ResultEvent result = (ResultEvent) events.getLast();
        assertThat(result.subtype()).isNotEmpty();
        assertThat(result.terminalReason()).isNotEmpty();
        result.permissionDenials().forEach(d -> assertThat(d.toolName()).isNotEmpty());
        events.stream()
                .filter(e -> e instanceof AssistantMessageEvent)
                .map(e -> (AssistantMessageEvent) e)
                .forEach(a -> assertThat(a.content()).isNotEmpty());
    }

    private static Path scenarioDir() {
        Path current = Path.of(".").toAbsolutePath().normalize();
        while (current != null) {
            Path candidate = current.resolve("fixtures/fake-claude/scenarios");
            if (Files.isDirectory(candidate)) {
                return candidate;
            }
            current = current.getParent();
        }
        throw new AssertionError("Could not find fixtures/fake-claude/scenarios");
    }
}
