package dev.joao.skeptic.analyse.signals;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/** The default signal rules as JSON, to tweak in tests. */
final class RulesJson {
    private RulesJson() {}

    static String defaults() {
        try (InputStream in = Objects.requireNonNull(
                RulesJson.class.getResourceAsStream("/dev/joao/skeptic/analyse/internal/signals/signal-rules.json"))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static String withHighFanIn(int callers) {
        return defaults().replace("\"highFanInCallers\": 20", "\"highFanInCallers\": " + callers);
    }
}
