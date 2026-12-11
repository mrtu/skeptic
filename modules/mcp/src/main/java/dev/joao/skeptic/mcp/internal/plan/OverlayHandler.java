package dev.joao.skeptic.mcp.internal.plan;

import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.overlay.OverlayNote;
import dev.joao.skeptic.core.overlay.OverlayQuery;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@code overlay(symbol or module)}: the overlay's notes viewed at the scope's merge-base, the commit the overlay
 * describes. Every text is the overlay's, so it is untrusted: it is handed on as data, cleaned of control and format
 * characters and cut.
 */
public final class OverlayHandler implements ToolHandler {
    /** The longest contract or logic text, in code points. */
    static final int LONG_TEXT = 4_000;

    /** The longest flag, finding or surface text, in code points. */
    static final int SHORT_TEXT = 1_000;

    /** The most flags, findings and surfaces listed, each. */
    static final int ITEMS = 50;

    /** An overlay finding note: {@code <id> [<status>] <summary>}. */
    private static final Pattern FINDING = Pattern.compile("(\\S{1,100}) \\[([^\\]]{0,100})\\] (.*)", Pattern.DOTALL);

    private final Optional<OverlayQuery> overlay;
    private final ObjectMapper mapper;

    public OverlayHandler(Optional<OverlayQuery> overlay, ObjectMapper mapper) {
        this.overlay = overlay;
        this.mapper = mapper;
    }

    @Override
    public ToolResult execute(ReviewScope scope, JsonNode args) {
        if (overlay.isEmpty()) {
            return ToolResult.error(
                    "not_available",
                    "No overlay is configured for this Skeptic, so there are no overlay notes. This is not an empty"
                            + " result: read the code with source and symbol instead.");
        }
        List<OverlayNote> notes;
        String subject;
        if (args.hasNonNull("symbol")) {
            String text = args.get("symbol").asString("");
            SymbolId symbol;
            try {
                symbol = SymbolId.of(text);
            } catch (IllegalArgumentException e) {
                return ToolResult.error(
                        "invalid_input",
                        "symbol " + mapper.writeValueAsString(PlanText.clean(text, 200))
                                + " is not a symbol id. Use fqn or fqn#method(paramErasures), as symbol returns.");
            }
            notes = overlay.get().forSymbol(symbol, scope.base());
            subject = "symbol";
        } else {
            String module = args.path("module").asString("").strip();
            if (module.isEmpty()) {
                return ToolResult.error("invalid_input", "Give a symbol or a module.");
            }
            notes = overlay.get().forModule(module, scope.base());
            subject = "module";
        }
        return ToolResult.success(render(notes, subject));
    }

    private ObjectNode render(List<OverlayNote> notes, String subject) {
        ObjectNode out = mapper.createObjectNode();
        List<String> contracts = new ArrayList<>();
        List<String> logic = new ArrayList<>();
        ArrayNode flags = mapper.createArrayNode();
        ArrayNode findings = mapper.createArrayNode();
        ArrayNode surfaces = mapper.createArrayNode();
        TreeSet<String> modules = new TreeSet<>();
        boolean stale = false;
        boolean byName = false;
        int cut = 0;
        for (OverlayNote note : notes) {
            modules.add(PlanText.clean(note.module(), 200));
            stale |= note.stale();
            byName |= note.byName();
            switch (note.kind()) {
                case "contract" -> contracts.add(note.text());
                case "logic" -> logic.add(note.text());
                case "flag" -> {
                    if (flags.size() < ITEMS) {
                        flags.addObject()
                                .put("note", PlanText.clean(note.text(), SHORT_TEXT))
                                .put("evidence", note.path().map(p -> p.value()).orElse(""));
                    } else {
                        cut++;
                    }
                }
                case "finding" -> {
                    if (findings.size() < ITEMS) {
                        findings.add(finding(note.text()));
                    } else {
                        cut++;
                    }
                }
                default -> {
                    if (surfaces.size() < ITEMS) {
                        surfaces.addObject()
                                .put("kind", PlanText.clean(note.kind(), 40))
                                .put("text", PlanText.clean(note.text(), SHORT_TEXT));
                    } else {
                        cut++;
                    }
                }
            }
        }
        if (!contracts.isEmpty()) {
            out.put("contract", PlanText.clean(String.join("\n\n", contracts), LONG_TEXT));
        }
        if (!logic.isEmpty()) {
            out.put("logic", PlanText.clean(String.join("\n\n", logic), LONG_TEXT));
        }
        out.set("flags", flags);
        out.set("findings", findings);
        out.put("stale", stale);
        if (!surfaces.isEmpty()) {
            out.set("surfaces", surfaces);
        }
        ArrayNode moduleNames = out.putArray("modules");
        modules.forEach(moduleNames::add);
        if (byName) {
            out.put("byName", true);
        }
        List<String> said = new ArrayList<>();
        if (notes.isEmpty()) {
            said.add("The overlay has no notes for this " + subject + ".");
        }
        if (byName) {
            said.add("Some notes were joined to the symbol by name only, not through the index: they may be about"
                    + " another declaration of that name.");
        }
        if (stale) {
            said.add("Some notes are stale: their file changed since the overlay was written. Check them against"
                    + " the code.");
        }
        if (cut > 0) {
            said.add(cut + " more notes were left out.");
        }
        if (!said.isEmpty()) {
            out.put("note", String.join(" ", said));
        }
        return out;
    }

    private ObjectNode finding(String text) {
        ObjectNode node = mapper.createObjectNode();
        Matcher m = FINDING.matcher(text);
        if (m.matches()) {
            node.put("id", PlanText.clean(m.group(1), 100))
                    .put("summary", PlanText.clean(m.group(3), SHORT_TEXT))
                    .put("status", PlanText.clean(m.group(2), 100));
        } else {
            node.put("id", "").put("summary", PlanText.clean(text, SHORT_TEXT)).put("status", "open");
        }
        return node;
    }
}
