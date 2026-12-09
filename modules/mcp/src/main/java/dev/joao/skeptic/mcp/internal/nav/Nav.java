package dev.joao.skeptic.mcp.internal.nav;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.Confidence;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * What the navigation handlers share: the commit a call may read, the index gate and the wire form of call sites.
 *
 * <p>The commit always comes from the {@link ReviewScope}: {@code side} picks the scope's base (the merge-base) or
 * head, and no argument can name another commit (the schemas set {@code additionalProperties: false}).
 */
final class Nav {
    /** Longest piece of untrusted text quoted in a message, in code points. */
    private static final int SNIPPET = 200;

    private static final ObjectMapper JSON = JsonMapper.builder().build();

    private Nav() {}

    /** The side and commit a call reads, from the scope only. */
    record Pinned(Side side, CommitSha commit) {
        String label() {
            return side + " commit " + commit.shortHex();
        }
    }

    /** The commit for the {@code side} argument, HEAD when it is absent. The registry has checked the value. */
    static Pinned pinned(ReviewScope scope, JsonNode args) {
        Side side = args.path("side").asString("HEAD").equals("BASE") ? Side.BASE : Side.HEAD;
        return at(scope, side);
    }

    static Pinned at(ReviewScope scope, Side side) {
        return new Pinned(side, side == Side.BASE ? scope.base() : scope.head());
    }

    /**
     * An error when the commit's index is not {@code READY}, saying so plainly (DESIGN §9.4): the agent must never
     * take a missing index for "no callers" or "no symbols".
     */
    static Optional<ToolResult> notReady(CodeFacts facts, Pinned at) {
        Optional<IndexStatus> status = facts.status(at.commit());
        if (status.isEmpty()) {
            return Optional.of(ToolResult.error(
                    "not_indexed",
                    "The " + at.label() + " has not been indexed, so there is no call graph or symbol table for it."
                            + " This is not an empty result. Read the code with source and grep instead",
                    details(at, "NOT_INDEXED")));
        }
        return switch (status.get().state()) {
            case READY -> Optional.empty();
            case INDEXING ->
                Optional.of(ToolResult.error(
                        "indexing",
                        "The " + at.label() + " is still being indexed, so its call graph is not available yet."
                                + " This is not an empty result. Try again later, or use source and grep",
                        details(at, "INDEXING")));
            case FAILED ->
                Optional.of(ToolResult.error(
                        "index_failed",
                        "Indexing the " + at.label() + " failed, so there is no call graph or symbol table for it."
                                + " This is not an empty result. Read the code with source and grep instead",
                        details(at, "FAILED")));
        };
    }

    private static String details(Pinned at, String state) {
        return "side=" + at.side() + " commit=" + at.commit().hex() + " index=" + state;
    }

    /** The symbol argument as an id, or an error the agent can act on. */
    static Parsed<SymbolId> symbol(JsonNode args, String field) {
        String text = args.path(field).asString("");
        try {
            return new Parsed<>(Optional.of(SymbolId.of(text)), Optional.empty());
        } catch (IllegalArgumentException e) {
            return new Parsed<>(
                    Optional.empty(),
                    Optional.of(ToolResult.error(
                            "invalid_symbol",
                            field + " " + quote(text) + " is not a symbol id. Give an id such as"
                                    + " io.x.Foo#bar(java.lang.String), as the symbol tool returns it")));
        }
    }

    /** A parsed argument or the error to return. */
    record Parsed<T>(Optional<T> value, Optional<ToolResult> error) {}

    static ToolResult unknownSymbol(SymbolId id, Pinned at) {
        return ToolResult.error(
                "unknown_symbol",
                "No symbol " + quote(id.value()) + " is declared at the " + at.label()
                        + ". Find its id with the symbol tool. Ids are fqn#method(paramErasures), nested types use $");
    }

    /** Untrusted text as a JSON string literal, cut, so it cannot change the shape of the message around it. */
    static String quote(String text) {
        String cut = text;
        if (text.codePointCount(0, text.length()) > SNIPPET) {
            cut = text.substring(0, text.offsetByCodePoints(0, SNIPPET)) + "…";
        }
        return JSON.writeValueAsString(cut);
    }

    /** An enum constant on the wire: lower case, as in {@code method_ref} or {@code dispatch}. */
    static String wire(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }

    /** A call site with its confidence and "via" marks, and a note on any edge that is not a resolved call. */
    static ObjectNode site(ObjectNode node, CallSite site) {
        node.put("caller", site.caller().value());
        node.put("callee", site.callee().value());
        node.put("path", site.path().value());
        node.put("line", Math.max(1, site.line()));
        node.put("kind", wire(site.kind()));
        node.put("confidence", wire(site.confidence()));
        site.via().ifPresent(via -> node.put("via", via.value()));
        node.put("depth", site.depth());
        confidenceNote(site.confidence(), site.via()).ifPresent(note -> node.put("note", note));
        return node;
    }

    static Optional<String> confidenceNote(Confidence confidence, Optional<SymbolId> via) {
        return switch (confidence) {
            case RESOLVED -> Optional.empty();
            case DISPATCH ->
                Optional.of("possible call through dynamic dispatch"
                        + via.map(v -> " via " + v.value()).orElse("")
                        + ": the source calls the overridden method, and this override runs only for some receivers");
            case NAME ->
                Optional.of("name-based edge: the call did not resolve and was matched by name only, so it may be"
                        + " another method of that name");
        };
    }

    /** Puts the {@code truncated} flag, and a note when it is set, so a cut list never reads as complete. */
    static void truncated(ObjectNode result, boolean truncated, String sentence) {
        result.put("truncated", truncated);
        if (truncated) {
            note(result, sentence);
        }
    }

    /** Adds a sentence to the result's {@code note}, after any already there. */
    static void note(ObjectNode result, String sentence) {
        String before = result.path("note").asString("");
        result.put("note", before.isEmpty() ? sentence : before + " " + sentence);
    }

    /**
     * Why a search may find nothing although the code is used (DESIGN §9.4). "No callers found" is never dead code.
     */
    static List<String> emptyReasons(CodeFacts facts, Pinned at) {
        List<String> reasons = new ArrayList<>();
        reasons.add("Not proof of dead code: the index sees only calls written in Java source at this commit.");
        reasons.add("Reflection: code called by name at run time (Class.forName, Method.invoke, Jackson, JDBI)"
                + " has no call edge.");
        reasons.add("Spring or framework wiring: beans, @Bean methods, listeners, GraphQL and servlet wiring call it"
                + " without a call in the source.");
        Optional<IndexStatus> status = facts.status(at.commit());
        String unresolved = status.map(Nav::unresolved).orElse("");
        reasons.add("Unresolved types: a call whose receiver type did not resolve is matched by name only, or lost."
                + unresolved);
        reasons.add("Callers outside the indexed Java sources: generated code, other languages and other"
                + " repositories.");
        status.map(IndexStatus::skippedUnits).flatMap(Nav::skipped).ifPresent(reasons::add);
        return reasons;
    }

    /**
     * A note for a list that is not empty but may be incomplete, because the index skipped source files at the commit
     * (F18-3). Empty when it skipped none.
     */
    static Optional<String> skippedNote(CodeFacts facts, Pinned at) {
        int count = facts.status(at.commit()).map(IndexStatus::skippedUnits).orElse(0);
        if (count <= 0) {
            return Optional.empty();
        }
        return Optional.of("The index skipped " + count + (count == 1 ? " source file" : " source files") + " at the "
                + at.label() + ", so calls made from them are missing: this list may be incomplete.");
    }

    /** The reason for files the index skipped, when it skipped any (DESIGN §9.4). */
    static Optional<String> skipped(int count) {
        if (count <= 0) {
            return Optional.empty();
        }
        return Optional.of("Skipped files: " + count + (count == 1 ? " source file" : " source files")
                + " at this commit could not be indexed, so calls made from them are missing although the index is"
                + " ready.");
    }

    private static String unresolved(IndexStatus status) {
        StringBuilder out = new StringBuilder(String.format(
                Locale.ROOT, " %.1f%% of call sites resolved at this commit", status.resolutionRate() * 100));
        List<Map.Entry<String, Integer>> top = status.unresolvedTypes().entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue()
                        .reversed()
                        .thenComparing(Map.Entry.comparingByKey()))
                .limit(3)
                .toList();
        if (!top.isEmpty()) {
            out.append(", most unresolved under ");
            for (int i = 0; i < top.size(); i++) {
                out.append(i == 0 ? "" : ", ")
                        .append(quote(top.get(i).getKey()))
                        .append(" (")
                        .append(top.get(i).getValue())
                        .append(')');
            }
        }
        return out.append('.').toString();
    }
}
