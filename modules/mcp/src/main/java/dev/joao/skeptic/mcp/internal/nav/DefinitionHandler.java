package dev.joao.skeptic.mcp.internal.nav;

import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.code.CodeIntel;
import dev.joao.skeptic.core.code.ReferenceFact;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.mcp.internal.read.PathValidator;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code definition(path, line, col, side?)}: the declaration of the symbol used or declared at the position. A use
 * of a symbol declared outside the index (JDK, library, unresolved) answers its id and says it has no source here.
 */
public final class DefinitionHandler implements ToolHandler {
    private final CodeIntel intel;
    private final CodeFacts facts;
    private final ObjectMapper mapper;

    public DefinitionHandler(CodeIntel intel, CodeFacts facts, ObjectMapper mapper) {
        this.intel = intel;
        this.facts = facts;
        this.mapper = mapper;
    }

    @Override
    public ToolResult execute(ReviewScope scope, JsonNode args) {
        String pathText = args.path("path").asString("");
        Optional<ToolResult> pathError = PathValidator.validatePath(pathText);
        if (pathError.isPresent()) {
            return pathError.get();
        }
        Nav.Pinned at = Nav.pinned(scope, args);
        Optional<ToolResult> notReady = Nav.notReady(facts, at);
        if (notReady.isPresent()) {
            return notReady.get();
        }
        RepoPath path = RepoPath.of(pathText);
        int line = args.path("line").asInt();
        int col = args.path("col").asInt();

        ObjectNode result = mapper.createObjectNode();
        result.put("side", at.side().name());
        result.put("commit", at.commit().hex());
        Optional<SymbolFact> declaration = intel.definition(at.commit(), path, line, col);
        if (declaration.isPresent()) {
            SymbolFact fact = declaration.get();
            result.put("symbol", fact.id().value());
            result.put("kind", Nav.wire(fact.kind()));
            result.put("signature", fact.signature());
            result.put("path", fact.location().path().value());
            result.put("line", Math.max(1, fact.namePosition().line()));
            fact.javadoc().ifPresent(doc -> result.put("javadoc", doc));
            return ToolResult.success(result);
        }
        // The symbol by the queries' own rule, a caret just after a name on that name, as the declaration above: the
        // reference is looked up where the id came from, at the column or the one before it (wave UXa review, F22-6)
        Optional<ReferenceFact> atColumn = facts.referenceAt(at.commit(), path, line, col);
        Optional<SymbolId> target =
                intel.target(at.commit(), path, line, col).or(() -> atColumn.map(ReferenceFact::target));
        Optional<ReferenceFact> reference = target.flatMap(id -> atColumn.or(
                        () -> col > 1 ? facts.referenceAt(at.commit(), path, line, col - 1) : Optional.empty())
                .filter(r -> r.target().equals(id)));
        if (target.isPresent()) {
            result.put("symbol", target.get().value());
            Optional<dev.joao.skeptic.core.code.Confidence> confidence = reference.map(ReferenceFact::confidence);
            confidence.ifPresent(c -> result.put("confidence", Nav.wire(c)));
            Nav.note(
                    result,
                    "Declared outside the indexed source (JDK, a library or an unresolved type), so there is no"
                            + " location to show."
                            + confidence
                                    .flatMap(c -> Nav.confidenceNote(c, Optional.empty()))
                                    .map(n -> " This is a " + n + ".")
                                    .orElse(""));
            return ToolResult.success(result);
        }
        return ToolResult.error(
                "not_found",
                "No symbol is used or declared at " + Nav.quote(pathText) + " line " + line + " column " + col
                        + " at the " + at.label() + ". Columns are 1-based. Check the position with source");
    }
}
