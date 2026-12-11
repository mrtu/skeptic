package dev.joao.skeptic.graph;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.graph.internal.export.ExportJson;
import dev.joao.skeptic.graph.internal.export.GraphExporter;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Instant;

/**
 * The graph export and the id map of one commit under one path, format version 1 (GRF-3, overlay format §4 option B).
 * The overlay builder reads them instead of GitNexus: Skeptic's index is the source of truth for Java call edges and
 * symbol ids. The JSON form and its schema are in {@code modules/graph/README.md}, and the builder's own schemas
 * ({@code skeptic-graph.v1.json}, {@code skeptic-ids.v1.json}) validate it.
 *
 * <p>Both reads are for a {@code READY} commit: the caller checks its state first, and runs the read and the check in
 * one {@link CodeFacts#snapshot} so a re-index or prune landing between them is never half seen. A commit that is not
 * indexed has no facts, so its export would be empty, which reads as "no calls".
 */
public final class GraphExport {
    /** The {@code format} of a graph export. */
    public static final String GRAPH_FORMAT = ExportJson.GRAPH_FORMAT;

    /** The {@code format} of an id map. */
    public static final String IDS_FORMAT = ExportJson.IDS_FORMAT;

    /** The format version both exports carry. New optional keys keep it. */
    public static final int VERSION = ExportJson.VERSION;

    private GraphExport() {}

    /** The symbols, edges and entry points of {@code commit} under {@code scope}, as {@code facts} have them. */
    public static GraphDocument graph(
            CodeFacts facts, CommitSha commit, ExportScope scope, Instant generatedAt, String generatedBy) {
        return new GraphExporter(facts, commit, scope).graph(generatedAt, generatedBy);
    }

    /** The candidate ids per overlay name, file and kind of {@code commit} under {@code scope}. */
    public static IdsDocument ids(CodeFacts facts, CommitSha commit, ExportScope scope, Instant generatedAt) {
        return new GraphExporter(facts, commit, scope).ids(generatedAt);
    }

    /** Writes the export as JSON, UTF-8. The stream is flushed and left open. */
    public static void write(GraphDocument doc, OutputStream out) {
        ExportJson.write(doc, out);
    }

    /** Writes the id map as JSON, UTF-8. The stream is flushed and left open. */
    public static void write(IdsDocument doc, OutputStream out) {
        ExportJson.write(doc, out);
    }

    /**
     * Reads a graph export of version 1.
     *
     * @throws IllegalArgumentException when it is not one
     */
    public static GraphDocument readGraph(InputStream in) {
        return ExportJson.readGraph(in);
    }

    /**
     * Reads an id map of version 1.
     *
     * @throws IllegalArgumentException when it is not one
     */
    public static IdsDocument readIds(InputStream in) {
        return ExportJson.readIds(in);
    }
}
