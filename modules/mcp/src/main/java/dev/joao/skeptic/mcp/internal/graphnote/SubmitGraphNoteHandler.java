package dev.joao.skeptic.mcp.internal.graphnote;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.model.CodeRef;
import dev.joao.skeptic.core.model.CodeRefs;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.mcp.graphnote.GraphNoteSink;
import dev.joao.skeptic.mcp.graphnote.GraphNoteSink.Result;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalInt;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code submit_graph_note} (REF-4, code-refs-and-annotations §4). The registry checked the arguments' shape and
 * bounds against the contract first. The PR, the job and the commit come from the scope the registry passes, which the
 * transport resolved from the job's token: no argument can name them (the schema refuses unlisted properties). The
 * side picks the head or the merge-base of that scope.
 *
 * <p>The target is checked against the code index in one snapshot: the method exists, or the index has the call (a
 * call, dispatch or method reference at any confidence, which is kept) and the line falls inside the caller. A refusal
 * is a {@code rejected} result with what to fix, the agent's text JSON-quoted in it. Only a checked note reaches the
 * {@link GraphNoteSink}, built from the index's rows, with the text as given, and the sink enforces the run's cap and
 * drops repeats.
 */
public final class SubmitGraphNoteHandler implements ToolHandler {
    private final GraphNoteSink.Run run;
    private final GraphNoteSink sink;
    private final CodeIntel intel;
    private final CodeFacts facts;
    private final ObjectMapper mapper;

    public SubmitGraphNoteHandler(
            GraphNoteSink.Run run, GraphNoteSink sink, CodeIntel intel, CodeFacts facts, ObjectMapper mapper) {
        this.run = run;
        this.sink = sink;
        this.intel = intel;
        this.facts = facts;
        this.mapper = mapper;
    }

    @Override
    public ToolResult execute(ReviewScope scope, JsonNode args) {
        return facts.snapshot(f -> check(scope, args, intel.reading(f), f));
    }

    private ToolResult check(ReviewScope scope, JsonNode args, CodeIntel intel, CodeFacts facts) {
        JsonNode target = args.path("target");
        Optional<String> symbol = string(target, "symbol");
        Optional<String> caller = string(target, "caller");
        Optional<String> callee = string(target, "callee");
        OptionalInt line = target.path("line").isIntegralNumber()
                ? OptionalInt.of(target.path("line").asInt())
                : OptionalInt.empty();
        boolean onMethod = symbol.isPresent() && caller.isEmpty() && callee.isEmpty() && line.isEmpty();
        boolean onCall = symbol.isEmpty() && caller.isPresent() && callee.isPresent();
        if (!onMethod && !onCall) {
            return rejected(List.of("target is {symbol} for a note on a method, or {caller, callee} with an optional"
                    + " line for a note on a call, never both or neither"));
        }
        Side side = args.path("side").asString("HEAD").equals("BASE") ? Side.BASE : Side.HEAD;
        CommitSha commit = side == Side.BASE ? scope.base() : scope.head();
        Optional<String> notReady = IndexRefs.notReady(facts, side, commit);
        if (notReady.isPresent()) {
            return rejected(List.of(notReady.get()));
        }
        GraphNoteSink.NoteType note =
                GraphNoteSink.NoteType.valueOf(args.path("note").asString().toUpperCase(Locale.ROOT));
        String text = args.path("text").asString();

        GraphNoteSink.Note toStore;
        CodeRef ref;
        Optional<String> confidence = Optional.empty();
        if (onMethod) {
            IndexRefs.Checked<SymbolFact> found = IndexRefs.symbol(facts, side, commit, "symbol", symbol.get());
            if (found instanceof IndexRefs.Checked.Refused<SymbolFact> r) {
                return rejected(List.of(r.why()));
            }
            SymbolFact fact = ((IndexRefs.Checked.Found<SymbolFact>) found).value();
            toStore = new GraphNoteSink.Note(
                    scope.job(), scope.pr(), run, scope.head(), commit, side, fact.id(), Optional.empty(), note, text);
            ref = CodeRef.symbol(commit, side, fact.id());
        } else {
            IndexRefs.Checked<IndexRefs.Call> found =
                    IndexRefs.call(intel, facts, side, commit, caller.get(), callee.get(), line);
            if (found instanceof IndexRefs.Checked.Refused<IndexRefs.Call> r) {
                return rejected(List.of(r.why()));
            }
            IndexRefs.Call call = ((IndexRefs.Checked.Found<IndexRefs.Call>) found).value();
            toStore = new GraphNoteSink.Note(
                    scope.job(),
                    scope.pr(),
                    run,
                    scope.head(),
                    commit,
                    side,
                    call.caller().id(),
                    Optional.of(new GraphNoteSink.Call(
                            call.callee(),
                            call.kind(),
                            call.confidence(),
                            Optional.of(new GraphNoteSink.Site(call.path(), call.site())))),
                    note,
                    text);
            ref = CodeRef.call(
                    commit, side, call.caller().id(), call.callee(), call.path(), LineRange.line(call.site()));
            confidence = Optional.of(call.confidence().name().toLowerCase(Locale.ROOT));
        }
        return switch (sink.add(toStore)) {
            case Result.Stored s -> {
                ObjectNode out = mapper.createObjectNode();
                out.put("status", "accepted");
                out.put("id", s.id());
                out.put("ref", CodeRefs.format(ref));
                confidence.ifPresent(c -> out.put("confidence", c));
                yield ToolResult.success(out);
            }
            case Result.Duplicate d -> {
                ObjectNode out = mapper.createObjectNode();
                out.put("status", "duplicate");
                out.put("id", d.id());
                out.put("ref", CodeRefs.format(ref));
                out.putArray("errors").add("this note is already stored for this target: nothing new was stored");
                yield ToolResult.success(out);
            }
            case Result.Capped c ->
                rejected(List.of("this " + noun() + " already stored " + c.max() + " graph notes, the most one "
                        + noun() + " may. Nothing was stored. Keep the notes that matter most"));
            case Result.Refused r -> rejected(List.of(r.reason() + ". Nothing was stored"));
        };
    }

    private String noun() {
        return switch (run) {
            case REVIEW -> "review";
            case ASK -> "reply";
            case EXPLAIN -> "explanation";
        };
    }

    private static Optional<String> string(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isString() ? Optional.of(value.asString()) : Optional.empty();
    }

    private ToolResult rejected(List<String> errors) {
        ObjectNode out = mapper.createObjectNode();
        out.put("status", "rejected");
        ArrayNode list = out.putArray("errors");
        errors.forEach(list::add);
        return ToolResult.success(out);
    }
}
