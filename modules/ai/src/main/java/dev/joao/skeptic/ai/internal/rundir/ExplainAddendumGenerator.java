package dev.joao.skeptic.ai.internal.rundir;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.JsonNode;

/**
 * The addendum of an explanation (AI-9): mode, environment (no network, no shell, code through the MCP tools), the
 * explanation's tools from the contract, the data rule, the bounds and the writing style. It names only
 * {@code submit_explanation} and the read tools its contract entry's {@code reads} lists, and holds no text from the
 * PR: all of that is in {@code context/}, which it calls data.
 */
final class ExplainAddendumGenerator {
    /** The one tool an explanation answers with. */
    static final String SUBMIT = "submit_explanation";

    private final String template;
    private final JsonNode contract;
    private final String writingStyle;

    ExplainAddendumGenerator(InputStream template, JsonNode contract, String writingStyle) throws IOException {
        this.template = new String(template.readAllBytes(), StandardCharsets.UTF_8);
        this.contract = contract;
        this.writingStyle = writingStyle;
        tools(contract);
    }

    /**
     * The tools an explanation is served, in contract order: the read tools {@code submit_explanation}'s
     * {@code reads} names, then {@code submit_explanation}. Every one must be a tool of the contract, the read tools of
     * kind {@code read}.
     *
     * @throws IllegalStateException when the contract has no {@code submit_explanation} of kind {@code explain}, or
     *     its {@code reads} names a tool that is not a read tool of the contract
     */
    static List<String> tools(JsonNode contract) {
        JsonNode submit = definition(contract, SUBMIT);
        if (!submit.path("kind").asString().equals("explain")) {
            throw new IllegalStateException("the contract has no explain tool " + SUBMIT);
        }
        List<String> reads = new ArrayList<>();
        submit.path("reads").forEach(n -> reads.add(n.asString()));
        if (reads.isEmpty()) {
            throw new IllegalStateException(SUBMIT + " names no read tools");
        }
        List<String> names = new ArrayList<>();
        for (JsonNode tool : contract.path("tools")) {
            String name = tool.path("name").asString();
            if (reads.contains(name)) {
                if (!tool.path("kind").asString().equals("read")) {
                    throw new IllegalStateException(SUBMIT + " reads " + name + ", which is not a read tool");
                }
                names.add(name);
            }
        }
        if (names.size() != reads.size()) {
            List<String> missing = new ArrayList<>(reads);
            missing.removeAll(names);
            throw new IllegalStateException(SUBMIT + " reads tools the contract lacks: " + missing);
        }
        names.add(SUBMIT);
        return names;
    }

    private static JsonNode definition(JsonNode contract, String name) {
        for (JsonNode tool : contract.path("tools")) {
            if (tool.path("name").asString().equals(name)) {
                return tool;
            }
        }
        throw new IllegalStateException("the contract has no tool " + name);
    }

    String generate() {
        return AskAddendumGenerator.fill(
                template,
                Map.of("TOOLS", toolList(), "WRITING_STYLE", AskAddendumGenerator.writingStyleSection(writingStyle)),
                "explain");
    }

    private String toolList() {
        List<String> names = tools(contract);
        StringBuilder out = new StringBuilder();
        out.append("Answer with this tool only:\n\n- `")
                .append(SUBMIT)
                .append("`: ")
                .append(AskAddendumGenerator.firstSentence(definition(contract, SUBMIT)))
                .append('.');
        out.append("\n\nRead code with these, at the explanation's pinned commits:\n\n");
        List<String> read = new ArrayList<>();
        for (String name : names) {
            if (!name.equals(SUBMIT)) {
                read.add("`" + name + "`");
            }
        }
        out.append(String.join(", ", read)).append('.');
        out.append("\n\nThe navigation tools say when the code index is missing, running or busy: that is never an"
                + " empty result.");
        return out.toString();
    }
}
