package dev.joao.skeptic.mcp.internal.nav;

import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.CallerResult;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.mcp.internal.read.PathValidator;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code tests_for(path | symbol)}: test methods at the review's head that reference the symbol, or any symbol
 * declared in the file, directly or through calls up to {@link #CALL_DEPTH} deep. When head is not indexed, test
 * files are matched by name instead, and the result says so ({@code byName}).
 */
public final class TestsForHandler implements ToolHandler {
    /** How deep a test may call down to the symbol. */
    static final int CALL_DEPTH = 4;

    /** Most symbols of one file searched. */
    static final int MAX_TARGETS = 100;

    /** Most tests listed. */
    static final int MAX_TESTS = 200;

    /** Most enclosing symbols walked up from a reference to find its test method. */
    private static final int MAX_ENCLOSING = 16;

    private final CodeIntel intel;
    private final CodeFacts facts;
    private final GitObjects git;
    private final ObjectMapper mapper;

    public TestsForHandler(CodeIntel intel, CodeFacts facts, GitObjects git, ObjectMapper mapper) {
        this.intel = intel;
        this.facts = facts;
        this.git = git;
        this.mapper = mapper;
    }

    /** A test that reaches a target, by the shortest way found. */
    private record Hit(SymbolId test, String kind, int depth) {}

    @Override
    public ToolResult execute(ReviewScope scope, JsonNode args) {
        Optional<RepoPath> path = Optional.empty();
        Optional<SymbolId> symbol = Optional.empty();
        if (args.has("path")) {
            String text = args.path("path").asString("");
            Optional<ToolResult> pathError = PathValidator.validatePath(text);
            if (pathError.isPresent()) {
                return pathError.get();
            }
            path = Optional.of(RepoPath.of(text));
        } else {
            Nav.Parsed<SymbolId> parsed = Nav.symbol(args, "symbol");
            if (parsed.error().isPresent()) {
                return parsed.error().get();
            }
            symbol = parsed.value();
        }
        Nav.Pinned at = Nav.at(scope, Side.HEAD);
        Optional<ToolResult> notReady = Nav.notReady(facts, at);
        if (notReady.isPresent()) {
            String stem = path.isPresent() ? stem(path.get()) : topLevelSimpleName(symbol.orElseThrow());
            return byName(at, stem, notReady.get());
        }
        CommitSha head = at.commit();

        ObjectNode result = mapper.createObjectNode();
        result.put("side", at.side().name());
        result.put("commit", head.hex());
        result.put("byName", false);
        List<SymbolId> targets;
        boolean cut = false;
        if (symbol.isPresent()) {
            if (facts.symbol(head, symbol.get()).isEmpty()) {
                return Nav.unknownSymbol(symbol.get(), at);
            }
            targets = List.of(symbol.get());
        } else {
            List<SymbolFact> declared = facts.symbolsIn(head, path.orElseThrow());
            if (declared.isEmpty()) {
                result.putArray("tests");
                result.put("truncated", false);
                Nav.note(
                        result,
                        "No Java symbol is declared in " + Nav.quote(path.get().value()) + " at the " + at.label()
                                + ", so no test references it through the index. Use grep for other files.");
                return ToolResult.success(result);
            }
            cut = declared.size() > MAX_TARGETS;
            targets = declared.stream().limit(MAX_TARGETS).map(SymbolFact::id).toList();
        }

        Map<SymbolId, EntryPointFact> tests = facts.entryPoints(head).stream()
                .filter(e -> e.kind() == EntryPointKind.TEST)
                .collect(Collectors.toMap(EntryPointFact::symbol, Function.identity(), (a, b) -> a));
        Map<SymbolId, Hit> hits = new LinkedHashMap<>();
        for (SymbolId target : targets) {
            for (ReferenceFact ref : facts.referencesTo(head, target)) {
                testAround(head, ref.from(), tests.keySet())
                        .ifPresent(test -> keep(hits, new Hit(test, Nav.wire(ref.kind()), 1)));
            }
            CallerResult callers = intel.searchCallers(head, target, CALL_DEPTH);
            cut |= callers.truncated();
            for (CallSite site : callers.sites()) {
                if (tests.containsKey(site.caller())) {
                    keep(hits, new Hit(site.caller(), Nav.wire(site.kind()), site.depth()));
                }
            }
        }

        List<Hit> ordered = hits.values().stream()
                .sorted(Comparator.comparingInt(Hit::depth).thenComparing(Hit::test))
                .toList();
        cut |= ordered.size() > MAX_TESTS;
        ArrayNode out = result.putArray("tests");
        for (Hit hit : ordered.subList(0, Math.min(MAX_TESTS, ordered.size()))) {
            ObjectNode node = out.addObject();
            node.put("testClass", hit.test().typeName());
            node.put("testMethod", methodName(hit.test()));
            Optional<SymbolFact> fact = facts.symbol(head, hit.test());
            node.put("path", fact.map(f -> f.location().path().value()).orElse(""));
            node.put("line", fact.map(f -> Math.max(1, f.namePosition().line())).orElse(1));
            node.put("referenceKind", hit.kind());
            node.put("depth", hit.depth());
        }
        Nav.truncated(result, cut, "Cut at a search limit: more tests may reference it than are listed.");
        if (ordered.isEmpty()) {
            Nav.note(
                    result,
                    "No indexed test reaches it within " + CALL_DEPTH + " calls. Tests may still cover it through"
                            + " reflection, Spring wiring, deeper calls or tests in other languages.");
        }
        return ToolResult.success(result);
    }

    private static void keep(Map<SymbolId, Hit> hits, Hit hit) {
        hits.merge(hit.test(), hit, (a, b) -> b.depth() < a.depth() ? b : a);
    }

    /** The test method a reference is made from: the symbol itself or one around it (a lambda in the test). */
    private Optional<SymbolId> testAround(CommitSha head, SymbolId from, Set<SymbolId> tests) {
        Optional<SymbolId> current = Optional.of(from);
        Set<SymbolId> seen = new HashSet<>();
        for (int i = 0; i < MAX_ENCLOSING && current.isPresent() && seen.add(current.get()); i++) {
            if (tests.contains(current.get())) {
                return current;
            }
            current = facts.symbol(head, current.get()).flatMap(SymbolFact::enclosing);
        }
        return Optional.empty();
    }

    /** Test files whose name follows the file or class name, when the index can't say. */
    private ToolResult byName(Nav.Pinned at, String stem, ToolResult why) {
        Pattern test = Pattern.compile(
                "(?:" + Pattern.quote(stem) + "\\w*(?:Test|Tests|IT|TestCase)|Test" + Pattern.quote(stem) + ")\\.java");
        List<RepoPath> files = new ArrayList<>();
        for (RepoPath file : git.files(at.commit(), "**/*.java")) {
            if (test.matcher(file.fileName()).matches()) {
                files.add(file);
            }
        }
        ObjectNode result = mapper.createObjectNode();
        result.put("side", at.side().name());
        result.put("commit", at.commit().hex());
        result.put("byName", true);
        ArrayNode out = result.putArray("tests");
        for (RepoPath file : files.subList(0, Math.min(MAX_TESTS, files.size()))) {
            String name = file.fileName();
            out.addObject()
                    .put("testClass", name.substring(0, name.length() - ".java".length()))
                    .put("testMethod", "*")
                    .put("path", file.value())
                    .put("line", 1)
                    .put("referenceKind", "name");
        }
        result.put("truncated", files.size() > MAX_TESTS);
        String reason = why.error().map(ToolResult.ToolError::code).orElse("");
        Nav.note(
                result,
                "Matched by file name only, since the head commit has no usable index (" + reason
                        + "). These test classes are named" + " after " + Nav.quote(stem)
                        + ": they may not test it, and other tests may.");
        return ToolResult.success(result);
    }

    private static String stem(RepoPath path) {
        String name = path.fileName();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static String topLevelSimpleName(SymbolId id) {
        String type = id.typeName();
        String simple = type.substring(type.lastIndexOf('.') + 1);
        int dollar = simple.indexOf('$');
        return dollar > 0 ? simple.substring(0, dollar) : simple;
    }

    private static String methodName(SymbolId id) {
        String member = id.member();
        int paren = member.indexOf('(');
        return paren < 0 ? member : member.substring(0, paren);
    }
}
