package dev.joao.skeptic.ai.internal.canary;

import dev.joao.skeptic.ai.canary.PreflightLedger;
import dev.joao.skeptic.ai.canary.PreflightResult;
import dev.joao.skeptic.ai.runner.RunStatus;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** {@link PreflightLedger} as an append-only JSON lines file. Unreadable lines are skipped. */
public final class FilePreflightLedger implements PreflightLedger {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final Path file;

    public FilePreflightLedger(Path file) {
        this.file = file;
    }

    @Override
    public synchronized void record(PreflightResult result) throws IOException {
        ObjectNode node = JSON.createObjectNode();
        node.put("cliVersion", result.cliVersion());
        node.put("templateHash", result.templateHash());
        node.put("passed", result.passed());
        node.put("runStatus", result.runStatus().name());
        node.put("costUsd", result.costUsd());
        node.put("at", result.at().toString());
        ArrayNode checks = node.putArray("checks");
        for (PreflightResult.Check check : result.checks()) {
            checks.addObject()
                    .put("name", check.name())
                    .put("passed", check.passed())
                    .put("detail", check.detail());
        }
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(
                file,
                JSON.writeValueAsString(node) + "\n",
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
    }

    @Override
    public synchronized Optional<PreflightResult> latest(String cliVersion, String templateHash) throws IOException {
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        Optional<PreflightResult> found = Optional.empty();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            Optional<PreflightResult> parsed = parse(line);
            if (parsed.isPresent()
                    && parsed.get().cliVersion().equals(cliVersion)
                    && parsed.get().templateHash().equals(templateHash)) {
                found = parsed;
            }
        }
        return found;
    }

    /** Timeout notes go beside the ledger, so a reader of results never sees one. */
    @Override
    public synchronized int noteTimeout(PreflightResult timedOut) throws IOException {
        Path notes = notes();
        ObjectNode node = JSON.createObjectNode();
        node.put("cliVersion", timedOut.cliVersion());
        node.put("templateHash", timedOut.templateHash());
        node.put("at", timedOut.at().toString());
        Path parent = notes.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.writeString(
                notes,
                JSON.writeValueAsString(node) + "\n",
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND);
        Optional<Instant> since =
                latest(timedOut.cliVersion(), timedOut.templateHash()).map(PreflightResult::at);
        int count = 0;
        for (String line : Files.readAllLines(notes, StandardCharsets.UTF_8)) {
            try {
                JsonNode note = JSON.readTree(line);
                Instant at = Instant.parse(note.path("at").asString(""));
                if (note.path("cliVersion").asString("").equals(timedOut.cliVersion())
                        && note.path("templateHash").asString("").equals(timedOut.templateHash())
                        && since.map(at::isAfter).orElse(true)) {
                    count++;
                }
            } catch (JacksonException | java.time.format.DateTimeParseException unreadable) {
                // Skipped, as an unreadable ledger line is
            }
        }
        return count;
    }

    private Path notes() {
        return file.resolveSibling(file.getFileName() + ".timeouts");
    }

    private static Optional<PreflightResult> parse(String line) {
        try {
            JsonNode node = JSON.readTree(line);
            List<PreflightResult.Check> checks = new ArrayList<>();
            for (JsonNode check : node.path("checks")) {
                checks.add(new PreflightResult.Check(
                        check.path("name").asString(""),
                        check.path("passed").asBoolean(false),
                        check.path("detail").asString("")));
            }
            return Optional.of(new PreflightResult(
                    node.path("cliVersion").asString(""),
                    node.path("templateHash").asString(""),
                    node.path("passed").asBoolean(false),
                    checks,
                    RunStatus.valueOf(node.path("runStatus").asString("FAILED")),
                    node.path("costUsd").asDouble(0),
                    Instant.parse(node.path("at").asString(""))));
        } catch (JacksonException | IllegalArgumentException | java.time.format.DateTimeParseException e) {
            return Optional.empty();
        }
    }
}
