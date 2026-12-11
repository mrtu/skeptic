package dev.joao.skeptic.analyse.internal.plan;

import dev.joao.skeptic.analyse.changes.ChangeKind;
import dev.joao.skeptic.analyse.changes.ChangeSet;
import dev.joao.skeptic.analyse.changes.ChangedFile;
import dev.joao.skeptic.analyse.changes.FileHunk;
import dev.joao.skeptic.analyse.impact.Answer;
import dev.joao.skeptic.analyse.impact.Coverage;
import dev.joao.skeptic.analyse.impact.SymbolImpact;
import dev.joao.skeptic.analyse.plan.RiskBreakdown;
import dev.joao.skeptic.core.code.CallSite;
import dev.joao.skeptic.core.code.Edge;
import dev.joao.skeptic.core.code.EntryPath;
import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.SourceLocation;
import dev.joao.skeptic.core.git.DiffLine;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.Hunk;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.overlay.OverlayNote;
import dev.joao.skeptic.core.plan.Signal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A review unit's context bundle (DESIGN §6.6) in the shape of the {@code unit} MCP tool's output: hunks, enclosing
 * code, callers, callees, graph diff, tests, signals and overlay notes, plus the change kinds per symbol for the Flow
 * tab, the entry points reached, cross-cutting markers, the standards that apply, and how complete each answer is.
 *
 * <p>A bundle is at most {@link #MAX_BYTES} of UTF-8 JSON. Each list starts at a generous limit, and when the JSON is
 * still too large it is rendered again under tighter limits, then without the enclosing code, until it fits. What
 * was left out is listed under {@code cut}, so a cut list never reads as complete.
 */
public final class Bundles {
    /** The largest bundle, in bytes of UTF-8 JSON. */
    public static final int MAX_BYTES = 64 * 1024;

    private static final JsonMapper MAPPER = JsonMapper.builder().build();

    /** Longest line of code or diff kept, in characters. */
    private static final int LINE_CHARS = 400;

    /**
     * The limits of one rendering, from the most generous.
     *
     * @param symbols changed symbols listed with their kinds
     * @param hunks hunks kept, and lines kept in each
     * @param enclosing lines of enclosing code kept, 0 for none
     * @param sites callers and callees each
     * @param paths entry point paths and tests each
     * @param edges graph diff edges each way
     * @param notes overlay notes and signals each
     */
    record Limits(int symbols, int hunks, int hunkLines, int enclosing, int sites, int paths, int edges, int notes) {}

    static final List<Limits> STEPS = List.of(
            new Limits(200, 40, 300, 400, 100, 50, 100, 50),
            new Limits(200, 40, 300, 100, 20, 10, 20, 20),
            new Limits(100, 20, 60, 100, 20, 10, 20, 20),
            new Limits(100, 20, 60, 0, 20, 10, 20, 20),
            new Limits(50, 10, 20, 0, 10, 5, 10, 5),
            new Limits(20, 3, 10, 0, 0, 0, 0, 3),
            new Limits(0, 0, 0, 0, 0, 0, 0, 0));

    private Bundles() {}

    /** What a bundle is built from. */
    public record Context(ChangeSet changes, PrDiff diff, GitObjects git) {}

    /** The unit's bundle as JSON, at most {@link #MAX_BYTES}. */
    public static String of(String id, Units.Draft unit, RiskBreakdown risk, Context context) {
        return of(id, unit, risk, context, MAX_BYTES);
    }

    /** The bundle under a given cap, for tests. */
    static String of(String id, Units.Draft unit, RiskBreakdown risk, Context context, int maxBytes) {
        Material material = material(unit, context);
        String json = "";
        for (Limits limits : STEPS) {
            json = MAPPER.writeValueAsString(render(id, unit, risk, material, limits));
            if (json.getBytes(StandardCharsets.UTF_8).length <= maxBytes) {
                return json;
            }
        }
        ObjectNode last = MAPPER.createObjectNode();
        last.put("id", id);
        last.putArray("hunks");
        last.putArray("cut").add("everything but the id: the bundle is over " + maxBytes + " bytes");
        return MAPPER.writeValueAsString(last);
    }

    /**
     * What is read once, before rendering.
     *
     * @param files the unit's changed files, for the standards that apply
     */
    private record Material(
            List<FileHunk> hunks, List<String> enclosing, List<ChangedFile> files, List<String> notes) {}

    private static Material material(Units.Draft unit, Context context) {
        List<String> notes = new ArrayList<>();
        Map<String, FileHunk> hunks = new LinkedHashMap<>();
        for (SymbolImpact s : unit.symbols()) {
            for (FileHunk h : s.symbol().hunks()) {
                hunks.putIfAbsent(h.path().value() + " " + h.hunk().header(), h);
            }
        }
        for (ChangedFile f : unit.files()) {
            Optional<FileDiff> diff = context.diff().files().stream()
                    .filter(d -> d.path().equals(f.path()))
                    .findFirst();
            diff.ifPresent(d -> {
                if (d.binary()) {
                    notes.add("binary file without hunks: " + f.path().value());
                }
                d.hunks()
                        .forEach(
                                h -> hunks.putIfAbsent(f.path().value() + " " + h.header(), new FileHunk(f.path(), h)));
            });
            if (f.path().isJava() && !f.symbolsKnown()) {
                notes.add("symbols unknown for " + f.path().value() + ": an index side is not ready or skipped it");
            }
        }
        Set<RepoPath> paths = Set.copyOf(unit.paths());
        List<ChangedFile> files = unit.files().isEmpty()
                ? context.changes().files().stream()
                        .filter(f -> paths.contains(f.path()))
                        .toList()
                : unit.files();
        return new Material(List.copyOf(hunks.values()), enclosing(unit, context), files, notes);
    }

    /**
     * The declarations of the unit's symbols, each once: a member inside another listed declaration is left out.
     * Lines are read at the head, or at the merge-base for a removed symbol, each block headed by its path and lines.
     */
    private static List<String> enclosing(Units.Draft unit, Context context) {
        List<SourceLocation> heads = new ArrayList<>();
        List<CommitSha> commits = new ArrayList<>();
        for (SymbolImpact s : unit.symbols()) {
            boolean atHead = s.symbol().headLocation().isPresent();
            SourceLocation loc = s.symbol().location();
            boolean inside = false;
            for (int i = 0; i < heads.size(); i++) {
                SourceLocation o = heads.get(i);
                if (o.path().equals(loc.path())
                        && commits.get(i)
                                .equals(
                                        atHead
                                                ? context.changes().head()
                                                : context.changes().base())
                        && o.lines().start() <= loc.lines().start()
                        && o.lines().end() >= loc.lines().end()) {
                    inside = true;
                }
            }
            if (!inside) {
                heads.add(loc);
                commits.add(
                        atHead ? context.changes().head() : context.changes().base());
            }
        }
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < heads.size(); i++) {
            SourceLocation loc = heads.get(i);
            Optional<byte[]> blob = context.git().blob(commits.get(i), loc.path());
            if (blob.isEmpty()) {
                continue;
            }
            String[] file = new String(blob.get(), StandardCharsets.UTF_8).split("\n", -1);
            LineRange r = loc.lines();
            lines.add("// " + loc.path().value() + ":" + r.start() + "-" + r.end()
                    + (commits.get(i).equals(context.changes().head()) ? "" : " (merge-base)"));
            for (int n = r.start(); n <= r.end() && n <= file.length; n++) {
                lines.add(cut(file[n - 1]));
            }
        }
        return lines;
    }

    private static ObjectNode render(String id, Units.Draft unit, RiskBreakdown risk, Material m, Limits l) {
        ObjectNode root = MAPPER.createObjectNode();
        List<String> cut = new ArrayList<>();
        root.put("id", id);
        root.put("title", unit.title());
        root.put("kind", unit.kind().name());
        root.put("layer", unit.layer().name());
        risk(root.putObject("risk"), risk);

        ArrayNode symbols = root.putArray("symbols");
        ObjectNode kinds = root.putObject("changeKinds");
        List<SymbolImpact> listed = limit(unit.symbols(), l.symbols(), "symbols", cut);
        for (SymbolImpact s : listed) {
            ObjectNode n = symbols.addObject();
            n.put("id", s.id().value());
            s.symbol().baseId().ifPresent(b -> n.put("baseId", b.value()));
            s.symbol().headId().ifPresent(h -> n.put("headId", h.value()));
            n.put("kind", s.symbol().kind().name());
            ArrayNode k = n.putArray("changeKinds");
            ArrayNode byId = kinds.putArray(s.id().value());
            for (ChangeKind c : s.symbol().kinds()) {
                k.add(kind(c));
                byId.add(kind(c));
            }
            n.put("path", s.symbol().location().path().value());
            n.put("startLine", s.symbol().location().lines().start());
            n.put("endLine", s.symbol().location().lines().end());
            n.put("side", s.symbol().headLocation().isPresent() ? "HEAD" : "BASE");
        }

        ArrayNode hunks = root.putArray("hunks");
        for (FileHunk h : limit(m.hunks(), l.hunks(), "hunks", cut)) {
            hunk(hunks.addObject(), h, l.hunkLines(), cut);
        }

        if (l.enclosing() > 0 && !m.enclosing().isEmpty()) {
            List<String> code = limit(m.enclosing(), l.enclosing(), "enclosing lines", cut);
            root.put("enclosing", String.join("\n", code));
        } else if (!m.enclosing().isEmpty()) {
            cut.add("enclosing: " + m.enclosing().size() + " lines left out");
        }

        sites(root.putArray("callers"), listed, SymbolImpact::callers, l.sites(), "callers", cut);
        sites(root.putArray("callees"), listed, SymbolImpact::callees, l.sites(), "callees", cut);

        ArrayNode entries = root.putArray("entryPoints");
        List<Map.Entry<SymbolId, EntryPath>> paths = flatten(listed, SymbolImpact::entryPoints);
        for (Map.Entry<SymbolId, EntryPath> e : limit(paths, l.paths(), "entry points", cut)) {
            ObjectNode n = entries.addObject();
            n.put("symbol", e.getKey().value());
            entryPoint(n.putObject("entryPoint"), e.getValue().entryPoint());
            ArrayNode path = n.putArray("path");
            path.add(e.getValue().entryPoint().symbol().value());
            e.getValue().steps().forEach(c -> path.add(c.callee().value()));
        }

        ArrayNode cross = root.putArray("crossCutting");
        for (SymbolImpact s : listed) {
            s.crossCutting().ifPresent(c -> {
                ObjectNode n = cross.addObject();
                n.put("symbol", s.id().value());
                n.put("crossCutting", c.marker().symbol().value());
                n.put("kind", c.marker().kind().name());
                n.put("wraps", c.marker().wraps());
                n.put("self", c.self());
                n.put("summary", c.summary());
                ArrayNode sample = n.putArray("sample");
                c.marker().sample().forEach(e -> sample.add(e.displayName()));
            });
        }

        ObjectNode graphDiff = root.putObject("graphDiff");
        edges(graphDiff.putArray("added"), listed, SymbolImpact::added, l.edges(), "added edges", cut);
        edges(graphDiff.putArray("removed"), listed, SymbolImpact::removed, l.edges(), "removed edges", cut);
        graphDiff.put("coverage", worst(listed, SymbolImpact::added).name());

        Set<String> testNames = new LinkedHashSet<>();
        for (Map.Entry<SymbolId, EntryPath> e : flatten(listed, SymbolImpact::tests)) {
            testNames.add(e.getValue().entryPoint().displayName());
        }
        ArrayNode tests = root.putArray("tests");
        limit(List.copyOf(testNames), l.paths(), "tests", cut).forEach(tests::add);

        ArrayNode signals = root.putArray("signals");
        for (Signal s : limit(unit.signals(), l.notes(), "signals", cut)) {
            signals.add(s.kind() + " (" + s.weight() + "): " + s.message());
        }

        ObjectNode overlay = root.putObject("overlay");
        ArrayNode notes = overlay.putArray("notes");
        List<OverlayNote> all =
                listed.stream().flatMap(s -> s.overlay().stream()).toList();
        for (OverlayNote o : limit(all, l.notes(), "overlay notes", cut)) {
            ObjectNode n = notes.addObject();
            n.put("module", o.module());
            n.put("kind", o.kind());
            o.symbol().ifPresent(sym -> n.put("symbol", sym.value()));
            o.path().ifPresent(p -> n.put("path", p.value()));
            n.put("text", o.text());
            n.put("stale", o.stale());
            n.put("byName", o.byName());
        }

        ArrayNode files = root.putArray("files");
        for (ChangedFile f : unit.files()) {
            ObjectNode n = files.addObject();
            n.put("path", f.path().value());
            f.basePath().ifPresent(b -> n.put("basePath", b.value()));
            n.put("status", f.status().name());
            n.put("layer", f.layer().name());
        }

        standards(root.putObject("standards"), m);

        ObjectNode coverage = root.putObject("coverage");
        if (!listed.isEmpty()) {
            coverage.put("callers", worst(listed, SymbolImpact::callers).name());
            coverage.put("entryPoints", worst(listed, SymbolImpact::entryPoints).name());
            coverage.put("callees", worst(listed, SymbolImpact::callees).name());
            coverage.put("graphDiff", worst(listed, SymbolImpact::added).name());
            coverage.put("tests", worst(listed, SymbolImpact::tests).name());
        }
        root.put("traced", !listed.isEmpty());

        ArrayNode notesOut = root.putArray("notes");
        m.notes().forEach(notesOut::add);
        ArrayNode cutOut = root.putArray("cut");
        cut.forEach(cutOut::add);
        return root;
    }

    private static void risk(ObjectNode n, RiskBreakdown r) {
        n.put("total", r.total());
        n.put("layer", r.layer());
        n.put("callers", r.callers());
        n.put("entryPoints", r.entryPoints());
        n.put("signals", r.signals());
        n.put("noTest", r.noTest());
        n.put("testOrDocsOnly", r.testOrDocsOnly());
    }

    private static void hunk(ObjectNode n, FileHunk h, int maxLines, List<String> cut) {
        Hunk hunk = h.hunk();
        n.put("path", h.path().value());
        n.put("header", hunk.header());
        n.put("baseStart", hunk.baseStart());
        n.put("baseCount", hunk.baseCount());
        n.put("headStart", hunk.headStart());
        n.put("headCount", hunk.headCount());
        ArrayNode lines = n.putArray("lines");
        List<DiffLine> kept =
                limit(hunk.lines(), maxLines, "lines of " + h.path().value() + " " + hunk.header(), cut);
        for (DiffLine line : kept) {
            String prefix = switch (line.kind()) {
                case ADDED -> "+";
                case REMOVED -> "-";
                case CONTEXT -> " ";
            };
            lines.add(prefix + cut(line.text()));
        }
    }

    private static void sites(
            ArrayNode out,
            List<SymbolImpact> symbols,
            Function<SymbolImpact, Answer<CallSite>> answer,
            int max,
            String what,
            List<String> cut) {
        List<Map.Entry<SymbolId, CallSite>> all = flatten(symbols, answer);
        for (Map.Entry<SymbolId, CallSite> e : limit(all, max, what, cut)) {
            CallSite c = e.getValue();
            ObjectNode n = out.addObject();
            n.put("symbol", e.getKey().value());
            n.put("caller", c.caller().value());
            n.put("callee", c.callee().value());
            n.put("path", c.path().value());
            n.put("line", c.line());
            n.put("depth", c.depth());
            n.put("kind", c.kind().name());
            n.put("confidence", c.confidence().name());
            c.via().ifPresent(v -> n.put("via", v.value()));
        }
    }

    private static void edges(
            ArrayNode out,
            List<SymbolImpact> symbols,
            Function<SymbolImpact, Answer<Edge>> answer,
            int max,
            String what,
            List<String> cut) {
        Set<Edge> all = new LinkedHashSet<>();
        symbols.forEach(s -> all.addAll(answer.apply(s).items()));
        for (Edge e : limit(List.copyOf(all), max, what, cut)) {
            ObjectNode n = out.addObject();
            n.put("from", e.from().value());
            n.put("to", e.to().value());
            n.put("kind", e.kind().name());
        }
    }

    private static void entryPoint(ObjectNode n, EntryPointFact e) {
        n.put("symbol", e.symbol().value());
        n.put("kind", e.kind().name());
        n.put("displayName", e.displayName());
    }

    private static void standards(ObjectNode n, Material m) {
        Set<String> claudeMd = new LinkedHashSet<>();
        Set<String> references = new LinkedHashSet<>();
        for (ChangedFile f : m.files()) {
            f.claudeMd().forEach(p -> claudeMd.add(p.value()));
            references.addAll(f.skillReferences());
        }
        ArrayNode c = n.putArray("claudeMd");
        claudeMd.forEach(c::add);
        ArrayNode r = n.putArray("skillReferences");
        references.forEach(r::add);
    }

    private static <T> List<Map.Entry<SymbolId, T>> flatten(
            List<SymbolImpact> symbols, Function<SymbolImpact, Answer<T>> answer) {
        List<Map.Entry<SymbolId, T>> all = new ArrayList<>();
        for (SymbolImpact s : symbols) {
            for (T t : answer.apply(s).items()) {
                all.add(Map.entry(s.id(), t));
            }
        }
        return all;
    }

    private static Coverage worst(List<SymbolImpact> symbols, Function<SymbolImpact, Answer<?>> answer) {
        Coverage c = Coverage.COMPLETE;
        for (SymbolImpact s : symbols) {
            c = c.worst(answer.apply(s).coverage());
        }
        return c;
    }

    private static <T> List<T> limit(List<T> all, int max, String what, List<String> cut) {
        if (all.size() <= max) {
            return all;
        }
        cut.add(what + ": " + max + " of " + all.size() + " kept");
        return all.subList(0, max);
    }

    private static String kind(ChangeKind kind) {
        return kind.name().toLowerCase(Locale.ROOT);
    }

    private static String cut(String line) {
        return line.length() <= LINE_CHARS ? line : line.substring(0, LINE_CHARS) + "…";
    }
}
