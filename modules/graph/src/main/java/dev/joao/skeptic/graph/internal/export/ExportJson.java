package dev.joao.skeptic.graph.internal.export;

import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.ReferenceKind;
import dev.joao.skeptic.core.code.SymbolKind;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.graph.ExportScope;
import dev.joao.skeptic.graph.GraphDocument;
import dev.joao.skeptic.graph.GraphDocument.Edge;
import dev.joao.skeptic.graph.GraphDocument.EntryPoint;
import dev.joao.skeptic.graph.GraphDocument.Resolution;
import dev.joao.skeptic.graph.GraphDocument.Symbol;
import dev.joao.skeptic.graph.IdsDocument;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The JSON form of the exports (GRF-3), written with a streaming generator so the key order is the documented one and
 * a large export is never held twice. Optional keys are left out when absent, empty or false.
 */
public final class ExportJson {
    public static final String GRAPH_FORMAT = "skeptic-graph";
    public static final String IDS_FORMAT = "skeptic-ids";
    public static final int VERSION = 1;

    private static final JsonMapper JSON =
            JsonMapper.builder().disable(StreamWriteFeature.AUTO_CLOSE_TARGET).build();

    private ExportJson() {}

    public static void write(GraphDocument doc, OutputStream out) {
        try (JsonGenerator g = JSON.createGenerator(out)) {
            g.writeStartObject();
            header(g, GRAPH_FORMAT, doc.commit(), doc.scope(), doc.generatedAt());
            g.writeStringProperty("generatedBy", doc.generatedBy());
            if (doc.skipped() > 0) {
                g.writeNumberProperty("skipped", doc.skipped());
            }
            g.writeArrayPropertyStart("symbols");
            for (Symbol s : doc.symbols()) {
                symbol(g, s);
            }
            g.writeEndArray();
            g.writeArrayPropertyStart("edges");
            for (Edge e : doc.edges()) {
                edge(g, e);
            }
            g.writeEndArray();
            g.writeArrayPropertyStart("entryPoints");
            for (EntryPoint e : doc.entryPoints()) {
                entryPoint(g, e);
            }
            g.writeEndArray();
            g.writeEndObject();
        }
    }

    public static void write(IdsDocument doc, OutputStream out) {
        try (JsonGenerator g = JSON.createGenerator(out)) {
            g.writeStartObject();
            header(g, IDS_FORMAT, doc.commit(), doc.scope(), doc.generatedAt());
            g.writeArrayPropertyStart("entries");
            for (IdsDocument.Entry e : doc.entries()) {
                g.writeStartObject();
                g.writeStringProperty("name", e.name());
                g.writeStringProperty("file", e.file().value());
                g.writeStringProperty("kind", e.kind().name());
                g.writeArrayPropertyStart("ids");
                for (SymbolId id : e.ids()) {
                    g.writeString(id.value());
                }
                g.writeEndArray();
                g.writeEndObject();
            }
            g.writeEndArray();
            g.writeEndObject();
        }
    }

    private static void header(JsonGenerator g, String format, CommitSha commit, ExportScope scope, Instant at) {
        g.writeStringProperty("format", format);
        g.writeNumberProperty("version", VERSION);
        g.writeStringProperty("commit", commit.hex());
        g.writeStringProperty("scope", scope.path());
        g.writeStringProperty("generatedAt", DateTimeFormatter.ISO_INSTANT.format(at));
    }

    private static void symbol(JsonGenerator g, Symbol s) {
        g.writeStartObject();
        g.writeStringProperty("id", s.id().value());
        g.writeStringProperty("kind", s.kind().name());
        if (!s.name().isEmpty()) {
            g.writeStringProperty("name", s.name());
        }
        g.writeStringProperty("file", s.file().value());
        g.writeArrayPropertyStart("lines");
        g.writeNumber(s.lines().start());
        g.writeNumber(s.lines().end());
        g.writeEndArray();
        if (s.enclosing().isPresent()) {
            g.writeStringProperty("enclosing", s.enclosing().get().value());
        }
        if (!s.overrides().isEmpty()) {
            g.writeArrayPropertyStart("overrides");
            for (SymbolId id : s.overrides()) {
                g.writeString(id.value());
            }
            g.writeEndArray();
        }
        if (s.parameterCount().isPresent()) {
            g.writeNumberProperty("parameterCount", s.parameterCount().get());
        }
        if (!s.modifiers().isEmpty()) {
            g.writeArrayPropertyStart("modifiers");
            for (String m : s.modifiers()) {
                g.writeString(m);
            }
            g.writeEndArray();
        }
        g.writeEndObject();
    }

    private static void edge(JsonGenerator g, Edge e) {
        g.writeStartObject();
        g.writeStringProperty("from", e.from().value());
        g.writeStringProperty("to", e.to().value());
        g.writeStringProperty("kind", e.kind().name());
        g.writeStringProperty("resolution", e.resolution().wire());
        g.writeNumberProperty("line", e.line());
        if (e.via().isPresent()) {
            g.writeStringProperty("via", e.via().get().value());
        }
        if (e.crossCutting()) {
            g.writeBooleanProperty("crossCutting", true);
        }
        g.writeEndObject();
    }

    private static void entryPoint(JsonGenerator g, EntryPoint e) {
        g.writeStartObject();
        g.writeStringProperty("symbol", e.symbol().value());
        g.writeStringProperty("kind", e.kind().name());
        g.writeStringProperty("display", e.display());
        if (e.crossCutting()) {
            g.writeBooleanProperty("crossCutting", true);
        }
        if (!e.detail().isEmpty()) {
            g.writeName("detail");
            g.writeStartObject();
            for (Map.Entry<String, String> d : e.detail().entrySet()) {
                g.writeStringProperty(d.getKey(), d.getValue());
            }
            g.writeEndObject();
        }
        g.writeEndObject();
    }

    // ------------------------------------------------------------------ reading

    /**
     * Reads a graph export of version 1.
     *
     * @throws IllegalArgumentException when the document is not one
     */
    public static GraphDocument readGraph(InputStream in) {
        JsonNode root = JSON.readTree(in);
        header(root, GRAPH_FORMAT);
        List<Symbol> symbols = new ArrayList<>();
        for (JsonNode s : array(root, "symbols")) {
            JsonNode lines = s.path("lines");
            symbols.add(new Symbol(
                    id(s, "id"),
                    SymbolKind.valueOf(text(s, "kind")),
                    s.path("name").asString(""),
                    RepoPath.of(text(s, "file")),
                    LineRange.of(lines.path(0).asInt(), lines.path(1).asInt()),
                    optionalId(s, "enclosing"),
                    ids(s.path("overrides")),
                    s.has("parameterCount")
                            ? Optional.of(s.path("parameterCount").asInt())
                            : Optional.empty(),
                    strings(s.path("modifiers"))));
        }
        List<Edge> edges = new ArrayList<>();
        for (JsonNode e : array(root, "edges")) {
            edges.add(new Edge(
                    id(e, "from"),
                    id(e, "to"),
                    ReferenceKind.valueOf(text(e, "kind")),
                    Resolution.valueOf(text(e, "resolution").toUpperCase(Locale.ROOT)),
                    e.path("line").asInt(),
                    optionalId(e, "via"),
                    e.path("crossCutting").asBoolean(false)));
        }
        List<EntryPoint> entryPoints = new ArrayList<>();
        for (JsonNode e : array(root, "entryPoints")) {
            Map<String, String> detail = new LinkedHashMap<>();
            for (Map.Entry<String, JsonNode> d : e.path("detail").properties()) {
                detail.put(d.getKey(), d.getValue().asString());
            }
            entryPoints.add(new EntryPoint(
                    id(e, "symbol"),
                    EntryPointKind.valueOf(text(e, "kind")),
                    text(e, "display"),
                    e.path("crossCutting").asBoolean(false),
                    detail));
        }
        return new GraphDocument(
                CommitSha.of(text(root, "commit")),
                ExportScope.parse(text(root, "scope")),
                Instant.parse(text(root, "generatedAt")),
                root.path("generatedBy").asString(""),
                symbols,
                edges,
                entryPoints,
                root.path("skipped").asInt(0));
    }

    /**
     * Reads an id map of version 1.
     *
     * @throws IllegalArgumentException when the document is not one
     */
    public static IdsDocument readIds(InputStream in) {
        JsonNode root = JSON.readTree(in);
        header(root, IDS_FORMAT);
        List<IdsDocument.Entry> entries = new ArrayList<>();
        for (JsonNode e : array(root, "entries")) {
            entries.add(new IdsDocument.Entry(
                    text(e, "name"),
                    RepoPath.of(text(e, "file")),
                    SymbolKind.valueOf(text(e, "kind")),
                    ids(e.path("ids"))));
        }
        return new IdsDocument(
                CommitSha.of(text(root, "commit")),
                ExportScope.parse(text(root, "scope")),
                Instant.parse(text(root, "generatedAt")),
                entries);
    }

    private static void header(JsonNode root, String format) {
        if (!format.equals(root.path("format").asString(""))
                || root.path("version").asInt(-1) != VERSION) {
            throw new IllegalArgumentException("not a " + format + " document of version " + VERSION);
        }
    }

    private static Iterable<JsonNode> array(JsonNode root, String name) {
        JsonNode node = root.path(name);
        if (!node.isArray()) {
            throw new IllegalArgumentException(name + " is not a list");
        }
        return node.values();
    }

    private static String text(JsonNode node, String name) {
        JsonNode value = node.path(name);
        if (!value.isString()) {
            throw new IllegalArgumentException(name + " is missing or not a string");
        }
        return value.asString();
    }

    private static SymbolId id(JsonNode node, String name) {
        return SymbolId.of(text(node, name));
    }

    private static Optional<SymbolId> optionalId(JsonNode node, String name) {
        return node.has(name) ? Optional.of(id(node, name)) : Optional.empty();
    }

    private static List<SymbolId> ids(JsonNode array) {
        return strings(array).stream().map(SymbolId::of).toList();
    }

    private static List<String> strings(JsonNode array) {
        List<String> out = new ArrayList<>();
        for (JsonNode v : array.values()) {
            out.add(v.asString());
        }
        return out;
    }
}
