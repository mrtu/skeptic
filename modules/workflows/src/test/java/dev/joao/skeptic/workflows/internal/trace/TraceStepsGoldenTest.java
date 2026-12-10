package dev.joao.skeptic.workflows.internal.trace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import dev.joao.skeptic.ai.stream.ResultEvent;
import dev.joao.skeptic.ai.stream.StreamEvent;
import dev.joao.skeptic.workflows.internal.trace.TraceStep.Kind;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;

/**
 * Every recorded trace in {@code fixtures/stream-json/} gives the step sequence in
 * {@code fixtures/jobs/trace-steps/<trace>.jsonl}, its turns are the {@code result}'s {@code num_turns}, and its final
 * cost is the {@code result}'s {@code total_cost_usd}. A missing golden file is written and the test fails, so a new
 * fixture's steps are looked at once before they are kept.
 */
class TraceStepsGoldenTest {

    static Stream<String> traces() throws IOException {
        try (Stream<Path> files = Files.list(Streams.fixtures("stream-json"))) {
            return files
                    .map(p -> p.getFileName().toString())
                    .filter(n -> n.endsWith(".jsonl"))
                    .sorted()
                    .toList()
                    .stream();
        }
    }

    @ParameterizedTest
    @MethodSource("traces")
    void stepsMatchTheGoldenFile(String trace) throws IOException {
        List<StreamEvent> events = Streams.parse(Streams.fixtures("stream-json").resolve(trace));
        TraceSteps steps = new TraceSteps(TracePrices.bundled());
        List<TraceSteps.Emitted> emitted = new ArrayList<>();
        events.forEach(e -> emitted.addAll(steps.on(e)));

        List<String> lines = emitted.stream().map(TraceStepsGoldenTest::line).toList();
        Path golden = Streams.fixtures("jobs").resolve("trace-steps").resolve(trace);
        if (!Files.exists(golden)) {
            Files.createDirectories(golden.getParent());
            Files.write(golden, lines, StandardCharsets.UTF_8);
            fail("Wrote " + golden + ": check it and run again");
        }
        assertThat(lines).containsExactlyElementsOf(Files.readAllLines(golden, StandardCharsets.UTF_8));
    }

    @ParameterizedTest
    @MethodSource("traces")
    void turnsAndFinalCostAreTheResults(String trace) {
        List<StreamEvent> events = Streams.parse(Streams.fixtures("stream-json").resolve(trace));
        ResultEvent result = events.stream()
                .filter(ResultEvent.class::isInstance)
                .map(ResultEvent.class::cast)
                .findFirst()
                .orElseThrow();
        TraceSteps steps = new TraceSteps(TracePrices.bundled());
        List<TraceStep> all = new ArrayList<>();
        for (StreamEvent event : events) {
            if (event == result) {
                // The turns counted from the stream, before the result says how many there were
                assertThat(steps.turns()).isEqualTo(result.numTurns());
                assertThat(all).extracting(TraceStep::turn).allMatch(t -> t >= 1 && t <= result.numTurns());
            }
            steps.on(event).forEach(e -> all.add(e.step()));
        }

        TraceStep last = all.getLast();
        assertThat(last.kind()).isEqualTo(Kind.RESULT);
        assertThat(last.turn()).isEqualTo(result.numTurns());
        assertThat(last.costUsd()).hasValue(result.totalCostUsd());
        assertThat(last.estimated()).contains(false);
        // Every usage before it is an estimate, and the estimates and tokens only grow
        List<TraceStep> usage = all.stream().filter(s -> s.kind() == Kind.USAGE).toList();
        assertThat(usage).isNotEmpty().allSatisfy(s -> assertThat(s.estimated()).contains(true));
        for (int i = 1; i < usage.size(); i++) {
            assertThat(usage.get(i).tokensIn().getAsLong())
                    .isGreaterThanOrEqualTo(usage.get(i - 1).tokensIn().getAsLong());
            assertThat(usage.get(i).costUsd().getAsDouble())
                    .isGreaterThanOrEqualTo(usage.get(i - 1).costUsd().getAsDouble());
        }
        // The manifest agrees on the turns
        JsonNode manifest = manifestEntry(trace);
        assertThat(last.turn()).isEqualTo(manifest.path("expectedTurns").asInt());
    }

    private static JsonNode manifestEntry(String trace) {
        try {
            JsonNode manifest = Streams.JSON.readTree(
                    Files.readString(Streams.fixtures("stream-json").resolve("manifest.json")));
            for (JsonNode entry : manifest) {
                if (entry.path("file").asString("").equals(trace)) {
                    return entry;
                }
            }
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("manifest.json unreadable", e);
        }
        throw new IllegalStateException(trace + " is not in manifest.json");
    }

    private static String line(TraceSteps.Emitted emitted) {
        Map<String, Object> line = new LinkedHashMap<>();
        line.put("type", emitted.type());
        line.put("summary", emitted.summary());
        line.put("detail", emitted.step().toDetail());
        return Streams.JSON.writeValueAsString(line);
    }
}
