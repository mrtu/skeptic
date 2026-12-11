package dev.joao.skeptic.app.api.code;

import dev.joao.skeptic.app.api.code.CodeJson.DefinitionJson;
import dev.joao.skeptic.app.api.code.CodeJson.IndexStateJson;
import dev.joao.skeptic.app.api.code.CodeJson.SymbolJson;
import dev.joao.skeptic.app.api.prs.PrHeads;
import dev.joao.skeptic.core.code.CodeFacts;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.Optional;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /api/code/{sha}/symbol?symbol=}: the declaration of a symbol by id, so a symbol-only code ref can open
 * code ({@code docs/design/code-refs-and-annotations.md} §2.4). Only commits a synced PR pinned are read, any other is
 * a 404, as for every code endpoint. {@code symbol} is absent when the ready index has no declaration of the id (a JDK,
 * library or unresolved symbol) and when the commit's index is not {@code READY}, which {@code index} says. One
 * snapshot answers both, and a busy index is a 503 ({@link CodeProblems}).
 */
@RestController
public class SymbolController {

    private final PrHeads heads;
    private final CodeFacts facts;

    public SymbolController(PrHeads heads, CodeFacts facts) {
        this.heads = heads;
        this.facts = facts;
    }

    @GetMapping(path = "/api/code/{sha}/symbol", produces = MediaType.APPLICATION_JSON_VALUE)
    public DefinitionJson symbol(@PathVariable("sha") String sha, @RequestParam("symbol") String symbol) {
        CommitSha commit = CodeController.pinned(heads, sha);
        SymbolId id = CodeIntelController.symbol(symbol);
        return facts.snapshot(f -> {
            IndexStateJson index = IndexStateJson.of(commit, f.status(commit));
            if (!index.ready()) {
                return new DefinitionJson(index, Optional.empty());
            }
            return new DefinitionJson(index, f.symbol(commit, id).map(SymbolJson::of));
        });
    }
}
