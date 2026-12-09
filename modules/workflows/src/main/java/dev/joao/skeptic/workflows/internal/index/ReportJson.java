package dev.joao.skeptic.workflows.internal.index;

import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.index.IndexReport;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * An {@link IndexReport} as JSON: what the child JVM hands its parent, and the {@code index} stage's payload. Absent
 * values are left out.
 */
public final class ReportJson {
    private static final ObjectMapper JSON = new ObjectMapper();

    private ReportJson() {}

    public static String write(IndexReport report) {
        ObjectNode node = JSON.createObjectNode();
        node.put("commit", report.commit().hex());
        node.put("state", report.state().name());
        node.put("files", report.files());
        node.put("generatedFiles", report.generatedFiles());
        node.put("resolutionRate", report.resolutionRate());
        node.put("callSites", report.callSites());
        ObjectNode unresolved = node.putObject("unresolvedTypes");
        report.unresolvedTypes().forEach(unresolved::put);
        ArrayNode missing = node.putArray("missingArtifacts");
        report.missingArtifacts().forEach(missing::add);
        node.put("compileErrors", report.compileErrors());
        report.error().ifPresent(e -> node.put("error", e));
        node.put("startedAt", report.startedAt().toString());
        report.finishedAt().ifPresent(f -> node.put("finishedAt", f.toString()));
        report.duration().ifPresent(d -> node.put("durationMs", d.toMillis()));
        report.heapPeakBytes().ifPresent(h -> node.put("heapPeakBytes", h));
        node.put("skippedUnits", report.skippedUnits());
        node.put("run", report.run());
        return JSON.writeValueAsString(node);
    }

    /**
     * Reads what {@link #write} wrote.
     *
     * @throws IllegalArgumentException when the text is not such a report
     */
    public static IndexReport read(String text) {
        try {
            JsonNode node = JSON.readTree(text);
            Map<String, Integer> unresolved = new LinkedHashMap<>();
            node.required("unresolvedTypes")
                    .properties()
                    .forEach(e -> unresolved.put(e.getKey(), e.getValue().asInt()));
            List<String> missing = new ArrayList<>();
            node.required("missingArtifacts").forEach(m -> missing.add(m.asString()));
            return new IndexReport(
                    CommitSha.of(node.required("commit").asString()),
                    IndexStatus.State.valueOf(node.required("state").asString()),
                    node.required("files").asInt(),
                    node.required("generatedFiles").asInt(),
                    node.required("resolutionRate").asDouble(),
                    node.required("callSites").asInt(),
                    unresolved,
                    missing,
                    node.required("compileErrors").asInt(),
                    text(node, "error"),
                    Instant.parse(node.required("startedAt").asString()),
                    text(node, "finishedAt").map(Instant::parse),
                    node.has("durationMs")
                            ? Optional.of(
                                    Duration.ofMillis(node.get("durationMs").asLong()))
                            : Optional.empty(),
                    node.has("heapPeakBytes")
                            ? OptionalLong.of(node.get("heapPeakBytes").asLong())
                            : OptionalLong.empty(),
                    // Absent in a report written before they were carried (wave M3 review)
                    node.has("skippedUnits") ? node.get("skippedUnits").asInt() : 0,
                    node.has("run") ? node.get("run").asLong() : 0);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Not an index report: " + e.getMessage(), e);
        }
    }

    private static Optional<String> text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? Optional.empty() : Optional.of(value.asString());
    }

    /** One line for a job event: the state, the figures and the reason or note. */
    public static String summary(IndexReport report) {
        StringBuilder text = new StringBuilder(report.state().name())
                .append(": ")
                .append(report.files())
                .append(" files, ")
                .append(report.generatedFiles())
                .append(" generated, ")
                .append(String.format(java.util.Locale.ROOT, "%.2f", report.resolutionRate() * 100))
                .append("% strict resolution, ")
                .append(report.callSites())
                .append(" call sites, ")
                .append(report.missingArtifacts().size())
                .append(" missing jars, ")
                .append(report.compileErrors())
                .append(" compile errors");
        if (report.skippedUnits() > 0) {
            text.append(", ").append(report.skippedUnits()).append(" files skipped");
        }
        report.duration().ifPresent(d -> text.append(", ").append(d.toMillis()).append(" ms"));
        report.heapPeakBytes()
                .ifPresent(h ->
                        text.append(", heap peak ").append(h / (1024 * 1024)).append(" MiB"));
        report.error().ifPresent(e -> text.append(". ").append(e));
        return text.toString();
    }
}
