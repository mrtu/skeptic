package dev.joao.skeptic.overlay.internal.propose;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.overlay.read.ModuleOverlay;
import dev.joao.skeptic.overlay.read.OverlayQuestion;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A learn proposal (DESIGN §10): a question and the files that answer it. Every file exists at the overlay commit and
 * belongs to the module, the one whose scope path is the longest prefix. A question the module already has is a
 * conflict the user may replace.
 */
final class LearnValidator {
    static final Set<String> KEYS = Set.of("module", "question", "files");

    private LearnValidator() {}

    static void validate(Check check, JsonNode payload) {
        Fields f = check.fields;
        f.onlyKeys(payload, "the learn proposal", KEYS);
        Optional<String> question =
                f.text(payload, "question", "question", check.sources.limits().question(), true);
        List<JsonNode> items = f.array(
                        payload, "files", "files", 1, check.sources.limits().learnFiles())
                .orElse(List.of());
        Set<RepoPath> files = new LinkedHashSet<>();
        for (int i = 0; i < items.size(); i++) {
            String label = "files: entry " + (i + 1);
            JsonNode item = items.get(i);
            if (!item.isString()) {
                check.problems.add(label + " must be a string");
                continue;
            }
            Optional<RepoPath> path = f.path(item.stringValue().strip(), label);
            if (path.isEmpty()) {
                continue;
            }
            if (!files.add(path.get())) {
                check.problems.add(label + " repeats " + Fields.quote(path.get()) + ". List each file once");
                continue;
            }
            if (!FindingValidator.inModule(check, label, path.get())) {
                continue;
            }
            check.overlay().ifPresent(overlay -> {
                if (check.sources.git().blobSize(overlay, path.get()).isEmpty()) {
                    check.problems.add(
                            label + ": " + Fields.quote(path.get()) + " does not exist at the overlay commit "
                                    + overlay.shortHex() + ". Give files the overlay describes");
                }
            });
        }
        if (question.isEmpty()) {
            return;
        }
        CommitSha viewed = check.overlay().orElse(check.context.base());
        Optional<ModuleOverlay> module = check.sources.reader().module(check.module, viewed);
        for (OverlayQuestion existing : module.map(ModuleOverlay::questions).orElse(List.of())) {
            if (sameQuestion(existing.question(), question.get())) {
                ObjectNode shown = Json.MAPPER.createObjectNode();
                shown.put("question", existing.question());
                ArrayNode list = shown.putArray("files");
                existing.files().forEach(list::add);
                shown.put("source", existing.source());
                check.conflict("question " + Fields.quote(existing.question()), Json.MAPPER.writeValueAsString(shown));
            }
        }
        if (check.overlay().isPresent() && check.problems.isEmpty()) {
            ObjectNode out = Json.MAPPER.createObjectNode();
            out.put("module", check.module);
            out.put("question", question.get());
            ArrayNode list = out.putArray("files");
            new ArrayList<>(files).forEach(p -> list.add("/" + p.value()));
            check.normalized = Optional.of(Json.MAPPER.writeValueAsString(out));
        }
    }

    /** Questions are the same when they differ only in case, spacing and a final question mark. */
    static boolean sameQuestion(String a, String b) {
        return key(a).equals(key(b));
    }

    private static String key(String question) {
        String text = question.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
        return text.endsWith("?") ? text.substring(0, text.length() - 1).strip() : text;
    }
}
