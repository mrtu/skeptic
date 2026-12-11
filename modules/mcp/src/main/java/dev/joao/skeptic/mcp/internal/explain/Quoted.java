package dev.joao.skeptic.mcp.internal.explain;

import tools.jackson.databind.ObjectMapper;

/** An agent's text in a message of Skeptic's: JSON-quoted, so it can't pass for Skeptic's words, and cut. */
final class Quoted {
    /** The most code points of the agent's text quoted. */
    static final int SNIPPET = 120;

    private static final ObjectMapper JSON = new ObjectMapper();

    private Quoted() {}

    static String of(String text) {
        String cut = text.codePointCount(0, text.length()) <= SNIPPET
                ? text
                : text.substring(0, text.offsetByCodePoints(0, SNIPPET - 1)) + "…";
        return JSON.writeValueAsString(cut);
    }
}
