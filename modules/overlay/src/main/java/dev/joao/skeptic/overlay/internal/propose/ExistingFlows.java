package dev.joao.skeptic.overlay.internal.propose;

import dev.joao.skeptic.overlay.internal.read.SafeFiles;
import dev.joao.skeptic.overlay.internal.read.Text;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;

/**
 * A module's existing flows, which the reader does not load: {@code meta.json} {@code flows[]} (today's shape, keyed by
 * question) and {@code flows.json} {@code flows[]} (version 1, overlay format P4). Read from the checkout through
 * {@link SafeFiles}, bounded, every text cleaned and cut. A file that is missing or fails holds no flows.
 */
final class ExistingFlows {
    static final long MAX_FILE_BYTES = 16L << 20;
    static final int MAX_FLOWS = 10_000;
    static final int SHOWN_CHARS = 4_000;

    /** One existing flow: its id and question when it has them, and its JSON to show beside a proposal. */
    record Flow(Optional<String> id, Optional<String> question, String json) {}

    private ExistingFlows() {}

    static List<Flow> of(Path checkout, String module) {
        SafeFiles files = new SafeFiles(checkout, MAX_FILE_BYTES);
        String dir = module.equals(".") ? ".ai/" : module + "/.ai/";
        List<Flow> out = new ArrayList<>();
        read(files, dir + "meta.json", out);
        read(files, dir + "flows.json", out);
        return List.copyOf(out);
    }

    private static void read(SafeFiles files, String relative, List<Flow> out) {
        if (!(files.read(relative) instanceof SafeFiles.Content content)) {
            return;
        }
        JsonNode root;
        try {
            root = Json.MAPPER.readTree(content.bytes());
        } catch (JacksonException e) {
            return;
        }
        if (root == null) {
            return;
        }
        for (JsonNode flow : root.path("flows")) {
            if (out.size() >= MAX_FLOWS) {
                return;
            }
            if (!flow.isObject()) {
                continue;
            }
            Optional<String> id = string(flow, "id");
            Optional<String> question = string(flow, "question");
            String json = Json.MAPPER.writeValueAsString(flow);
            out.add(new Flow(id, question, Text.clean(json, SHOWN_CHARS)));
        }
    }

    private static Optional<String> string(JsonNode flow, String key) {
        JsonNode node = flow.path(key);
        return node.isString()
                ? Optional.of(Text.cleanLine(node.stringValue(), Text.MAX_NAME_CHARS))
                : Optional.empty();
    }
}
