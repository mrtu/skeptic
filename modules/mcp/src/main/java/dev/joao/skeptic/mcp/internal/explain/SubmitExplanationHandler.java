package dev.joao.skeptic.mcp.internal.explain;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.model.CodeRef;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.mcp.explain.ExplainScope;
import dev.joao.skeptic.mcp.explain.ExplainSink;
import dev.joao.skeptic.mcp.explain.Explanation;
import dev.joao.skeptic.mcp.internal.graphnote.IndexRefs;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The handler of {@code submit_explanation} (AI-9). Bound to one {@link ExplainScope} when its registry is built: the
 * {@code ReviewScope} the registry passes is ignored, and no argument names a PR or commit (the schema forbids extra
 * properties). The arguments' shape and bounds were checked against the contract's schema and {@code validation}
 * block before this runs.
 *
 * <p>Keys are checked against the scope: a summary of a story the scope does not hold, a note on a symbol that is not
 * in its story's tree, and a repeat of a story or of a symbol within its story are dropped and counted, with the
 * agent's key quoted in the reason. Text is cleaned of control and format characters. A submission that keeps no
 * story is rejected, so the agent can fix its keys. Only what is kept reaches the {@link ExplainSink}, the one thing
 * this handler writes to.
 *
 * <p>REF-4: a stage note's {@code edge} must be a call the index has from the note's symbol at the head, and each of
 * {@code refs} a symbol the index has, lines of a file at that side's commit, or a call the index has. Skeptic builds
 * each kept one from the index's rows and the files, never from the agent's text. One that doesn't resolve is dropped
 * and counted ({@code refsDropped}): a dropped edge keeps its note on the symbol, a dropped ref leaves its number
 * unused. Without an index (the three-argument form) every edge and ref is dropped, and the old shape works as before.
 */
public final class SubmitExplanationHandler {
    private SubmitExplanationHandler() {}

    /** What edges and refs are checked against: the code index and the files at the scope's commits. */
    public record Index(CodeIntel intel, CodeFacts facts, GitObjects git) {}

    /** A handler with no index to check against: every edge and ref is dropped. */
    public static ToolHandler of(ExplainScope scope, ExplainSink sink, ObjectMapper mapper) {
        return (ignored, args) -> submit(scope, sink, Optional.empty(), mapper, args);
    }

    /** A handler that checks edges and refs against {@code index}, in one snapshot of it. */
    public static ToolHandler of(ExplainScope scope, ExplainSink sink, Index index, ObjectMapper mapper) {
        return (ignored, args) -> submit(scope, sink, Optional.of(index), mapper, args);
    }

    private static ToolResult submit(
            ExplainScope scope, ExplainSink sink, Optional<Index> index, ObjectMapper mapper, JsonNode args) {
        if (index.isPresent() && needsIndex(args)) {
            Index i = index.get();
            return i.facts().snapshot(f -> {
                Index read = new Index(i.intel().reading(f), f, i.git());
                return submit(scope, sink, new Checker(scope, Optional.of(read)), mapper, args);
            });
        }
        return submit(scope, sink, new Checker(scope, index), mapper, args);
    }

    private static boolean needsIndex(JsonNode args) {
        if (!args.path("refs").isEmpty()) {
            return true;
        }
        for (JsonNode story : args.path("stories")) {
            for (JsonNode note : story.path("stageNotes")) {
                if (note.has("edge")) {
                    return true;
                }
            }
        }
        return false;
    }

    private static ToolResult submit(
            ExplainScope scope, ExplainSink sink, Checker checker, ObjectMapper mapper, JsonNode args) {
        Map<String, Explanation.Story> kept = new LinkedHashMap<>();
        List<String> reasons = new ArrayList<>();
        int dropped = 0;
        for (JsonNode entry : args.path("stories")) {
            String story = entry.path("story").asString();
            JsonNode notes = entry.path("stageNotes");
            if (!scope.stories().containsKey(story)) {
                dropped += 1 + notes.size();
                reasons.add("story " + Quoted.of(story) + " is not in context/stories.md: its summary and "
                        + notes.size() + " note(s) dropped");
                continue;
            }
            if (kept.containsKey(story)) {
                dropped += 1 + notes.size();
                reasons.add("story " + story + " came twice: the repeat and its " + notes.size() + " note(s) dropped");
                continue;
            }
            Set<String> symbols = scope.stories().get(story);
            Set<String> seen = new HashSet<>();
            List<Explanation.StageNote> stageNotes = new ArrayList<>();
            for (JsonNode note : notes) {
                String symbol = note.path("symbol").asString();
                if (!symbols.contains(symbol)) {
                    dropped++;
                    reasons.add(
                            "symbol " + Quoted.of(symbol) + " is not in story " + story + "'s tree: its note dropped");
                } else if (!seen.add(symbol)) {
                    dropped++;
                    reasons.add(
                            "symbol " + Quoted.of(symbol) + " came twice in story " + story + ": the repeat dropped");
                } else {
                    Optional<Explanation.StageEdge> edge = Optional.empty();
                    JsonNode edgeNode = note.path("edge");
                    if (edgeNode.isObject()) {
                        edge = checker.edge(symbol, edgeNode, reasons);
                    }
                    stageNotes.add(new Explanation.StageNote(
                            symbol, clean(note.path("note").asString()), edge));
                }
            }
            kept.put(
                    story,
                    new Explanation.Story(story, clean(entry.path("flowSummary").asString()), stageNotes));
        }
        if (kept.isEmpty()) {
            List<String> errors = new ArrayList<>();
            errors.add("No story could be kept. Key each summary by a story id of context/stories.md and each note"
                    + " by a symbol id of that story's tree");
            errors.addAll(reasons.subList(0, Math.min(reasons.size(), Explanation.MAX_REASONS)));
            return rejected(mapper, errors);
        }
        List<Explanation.Citation> citations = new ArrayList<>();
        int n = 0;
        for (JsonNode ref : args.path("refs")) {
            n++;
            if (n > Explanation.MAX_REFS) {
                break;
            }
            checker.ref(n, ref, reasons).ifPresent(citations::add);
        }
        Explanation explanation =
                new Explanation(List.copyOf(kept.values()), dropped, reasons, citations, checker.dropped);
        if (!sink.submit(scope, explanation)) {
            return rejected(mapper, List.of("This explanation has ended: nothing more is kept"));
        }
        ObjectNode out = mapper.createObjectNode();
        out.put("status", "accepted");
        out.put("stories", explanation.stories().size());
        out.put("notes", explanation.notes());
        out.put("dropped", explanation.dropped());
        out.put("refs", explanation.refs().size());
        out.put("refsDropped", explanation.refsDropped());
        ArrayNode why = out.putArray("droppedReasons");
        explanation.droppedReasons().forEach(why::add);
        return ToolResult.success(out);
    }

    /** Checks edges and refs against the index and the files, counting what it drops. */
    private static final class Checker {
        private final ExplainScope scope;
        private final Optional<Index> index;
        private int dropped;

        Checker(ExplainScope scope, Optional<Index> index) {
            this.scope = scope;
            this.index = index;
        }

        /** The call {@code edge} names from {@code symbol} at the head, or empty with the reason added. */
        Optional<Explanation.StageEdge> edge(String symbol, JsonNode edge, List<String> reasons) {
            String callee = edge.path("callee").asString();
            OptionalInt line = edge.path("line").isIntegralNumber()
                    ? OptionalInt.of(edge.path("line").asInt())
                    : OptionalInt.empty();
            String why;
            if (index.isEmpty()) {
                why = "the code index can't be read here";
            } else {
                Index i = index.get();
                Optional<String> notReady = IndexRefs.notReady(i.facts(), Side.HEAD, scope.head());
                if (notReady.isPresent()) {
                    why = notReady.get();
                } else {
                    IndexRefs.Checked<IndexRefs.Call> call =
                            IndexRefs.call(i.intel(), i.facts(), Side.HEAD, scope.head(), symbol, callee, line);
                    if (call instanceof IndexRefs.Checked.Found<IndexRefs.Call> found) {
                        IndexRefs.Call c = found.value();
                        return Optional.of(new Explanation.StageEdge(
                                c.callee().value(),
                                c.path().value(),
                                c.site(),
                                c.confidence().name()));
                    }
                    why = ((IndexRefs.Checked.Refused<IndexRefs.Call>) call).why();
                }
            }
            dropped++;
            reasons.add("the edge of " + Quoted.of(symbol) + " was dropped, its note kept on the symbol: " + why);
            return Optional.empty();
        }

        /** Ref {@code n} as Skeptic builds it, or empty with the reason added. */
        Optional<Explanation.Citation> ref(int n, JsonNode ref, List<String> reasons) {
            Side side = ref.path("side").asString("HEAD").equals("BASE") ? Side.BASE : Side.HEAD;
            boolean symbol = ref.has("symbol");
            boolean lines = ref.has("path") || ref.has("start") || ref.has("end");
            boolean call = ref.has("caller") || ref.has("callee");
            int forms = (symbol ? 1 : 0) + (lines ? 1 : 0) + (call ? 1 : 0);
            String why;
            if (forms != 1
                    || (lines && !(ref.has("path") && ref.has("start") && ref.has("end")))
                    || (call && !(ref.has("caller") && ref.has("callee")))) {
                why = "it is not exactly one of {symbol}, {path, start, end, side} or {caller, callee}";
            } else if (index.isEmpty()) {
                why = "the code index can't be read here";
            } else {
                IndexRefs.Checked<CodeRef> checked = check(index.get(), side, ref, symbol, lines);
                if (checked instanceof IndexRefs.Checked.Found<CodeRef> found) {
                    return Optional.of(new Explanation.Citation(n, found.value()));
                }
                why = ((IndexRefs.Checked.Refused<CodeRef>) checked).why();
            }
            dropped++;
            reasons.add("ref [[" + n + "]] was dropped: " + why);
            return Optional.empty();
        }

        private IndexRefs.Checked<CodeRef> check(Index i, Side side, JsonNode ref, boolean symbol, boolean lines) {
            CommitSha commit = side == Side.BASE ? scope.base() : scope.head();
            if (lines) {
                String path = ref.path("path").asString();
                IndexRefs.Checked<LineRange> range = IndexRefs.lines(
                        i.git(),
                        side,
                        commit,
                        path,
                        ref.path("start").asInt(),
                        ref.path("end").asInt());
                if (range instanceof IndexRefs.Checked.Found<LineRange> found) {
                    return new IndexRefs.Checked.Found<>(CodeRef.lines(commit, side, RepoPath.of(path), found.value()));
                }
                return new IndexRefs.Checked.Refused<>(((IndexRefs.Checked.Refused<LineRange>) range).why());
            }
            Optional<String> notReady = IndexRefs.notReady(i.facts(), side, commit);
            if (notReady.isPresent()) {
                return new IndexRefs.Checked.Refused<>(notReady.get());
            }
            if (symbol) {
                IndexRefs.Checked<SymbolFact> fact = IndexRefs.symbol(
                        i.facts(), side, commit, "symbol", ref.path("symbol").asString());
                if (fact instanceof IndexRefs.Checked.Found<SymbolFact> found) {
                    SymbolFact f = found.value();
                    return new IndexRefs.Checked.Found<>(CodeRef.declaration(
                            commit,
                            side,
                            f.id(),
                            f.location().path(),
                            f.location().lines()));
                }
                return new IndexRefs.Checked.Refused<>(((IndexRefs.Checked.Refused<SymbolFact>) fact).why());
            }
            IndexRefs.Checked<IndexRefs.Call> call = IndexRefs.call(
                    i.intel(),
                    i.facts(),
                    side,
                    commit,
                    ref.path("caller").asString(),
                    ref.path("callee").asString(),
                    OptionalInt.empty());
            if (call instanceof IndexRefs.Checked.Found<IndexRefs.Call> found) {
                IndexRefs.Call c = found.value();
                return new IndexRefs.Checked.Found<>(
                        CodeRef.call(commit, side, c.caller().id(), c.callee(), c.path(), LineRange.line(c.site())));
            }
            return new IndexRefs.Checked.Refused<>(((IndexRefs.Checked.Refused<IndexRefs.Call>) call).why());
        }
    }

    private static ToolResult rejected(ObjectMapper mapper, List<String> errors) {
        ObjectNode out = mapper.createObjectNode();
        out.put("status", "rejected");
        ArrayNode list = out.putArray("errors");
        errors.forEach(list::add);
        return ToolResult.success(out);
    }

    /**
     * The model's text without control characters but line breaks, format characters (bidi overrides, zero-width
     * marks), separators or lone surrogates, stripped. Shown as text: its Markdown or HTML stays inert.
     */
    static String clean(String text) {
        String normalised = text.replace("\r\n", "\n").replace('\r', '\n');
        StringBuilder out = new StringBuilder(normalised.length());
        normalised.codePoints().forEach(cp -> {
            if (cp == '\n') {
                out.append('\n');
                return;
            }
            int type = Character.getType(cp);
            if (type == Character.CONTROL
                    || type == Character.FORMAT
                    || type == Character.LINE_SEPARATOR
                    || type == Character.PARAGRAPH_SEPARATOR
                    || type == Character.SURROGATE
                    || type == Character.PRIVATE_USE
                    || type == Character.UNASSIGNED) {
                return;
            }
            out.appendCodePoint(cp);
        });
        return out.toString().strip();
    }
}
