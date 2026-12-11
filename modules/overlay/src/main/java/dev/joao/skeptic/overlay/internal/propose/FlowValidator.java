package dev.joao.skeptic.overlay.internal.propose;

import dev.joao.skeptic.core.code.EntryPointFact;
import dev.joao.skeptic.core.code.EntryPointKind;
import dev.joao.skeptic.core.code.SymbolFact;
import dev.joao.skeptic.core.git.LineMapper.MappedRange;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A flow proposal in the version 1 shape (overlay format P4, DESIGN §10): a name, an entry point and steps by symbol
 * id, each saying how the one before it (the entry point, for the first) reaches it. At the overlay commit every step
 * and edge holds: the entry is an index entry point in the module, every step resolves to a symbol and its file, every
 * edge is confirmed by the index, and cited lines have the same text at the PR base and the overlay commit, rewritten
 * in overlay-commit numbering. A flow whose id or question the module already has is a conflict the user may replace.
 *
 * <p>When the overlay commit is not indexed, the symbol and edge checks are reported as not run, and run on approve.
 */
final class FlowValidator {
    static final Set<String> KEYS = Set.of("module", "id", "name", "description", "question", "entry", "steps");
    static final Set<String> ENTRY_KEYS = Set.of("kind", "id");
    static final Set<String> STEP_KEYS = Set.of("id", "edge", "via", "note", "line", "endLine", "file");
    private static final Pattern FLOW_ID = Pattern.compile("FL-[0-9a-f]{6,40}");
    private static final int ID_HEX = 12;

    private FlowValidator() {}

    /** One step as proposed, with its lines in PR-base numbering. */
    private record Step(
            SymbolId id,
            String edge,
            Optional<SymbolId> via,
            Optional<String> note,
            Optional<LineRange> lines,
            Optional<RepoPath> file) {}

    static void validate(Check check, JsonNode payload) {
        Fields f = check.fields;
        var limits = check.sources.limits();
        f.onlyKeys(payload, "the flow", KEYS);
        Optional<String> name = f.text(payload, "name", "name", limits.flowName(), true);
        Optional<String> description = f.text(payload, "description", "description", limits.flowDescription(), false);
        Optional<String> question = f.text(payload, "question", "question", limits.question(), false);
        Optional<String> givenId = f.text(payload, "id", "id", 64, false);
        givenId.filter(id -> !FLOW_ID.matcher(id).matches())
                .ifPresent(id -> check.problems.add("id " + Fields.quote(id) + " is not a flow id (FL- and hex digits)."
                        + " Leave it out: Skeptic computes it"));
        Optional<SymbolId> entry = Optional.empty();
        Optional<EntryPointKind> kind = Optional.empty();
        Optional<JsonNode> entryNode = f.object(payload, "entry", "entry");
        if (entryNode.isPresent()) {
            f.onlyKeys(entryNode.get(), "entry", ENTRY_KEYS);
            entry = f.symbol(entryNode.get(), "id", "entry: id", limits.identifier(), true);
            kind = f.oneOf(entryNode.get(), "kind", "entry: kind", kinds(), false)
                    .map(EntryPointKind::valueOf);
        }
        List<Step> steps = new ArrayList<>();
        List<JsonNode> items =
                f.array(payload, "steps", "steps", 1, limits.flowSteps()).orElse(List.of());
        for (int i = 0; i < items.size(); i++) {
            step(check, "step " + (i + 1), items.get(i)).ifPresent(steps::add);
        }
        if (entry.isEmpty() || steps.size() != items.size() || name.isEmpty()) {
            return;
        }
        String id =
                flowId(check.module, entry.get(), steps.stream().map(Step::id).toList());
        givenId.filter(given -> FLOW_ID.matcher(given).matches() && !given.equals(id))
                .ifPresent(given -> check.problems.add("id " + Fields.quote(given) + " is not this flow's id " + id
                        + ". Leave it out: Skeptic computes it"));
        conflicts(check, id, question);
        if (check.overlay().isEmpty() || !check.indexed("the flow's symbol and edge checks")) {
            return;
        }
        CommitSha overlay = check.overlay().get();
        Optional<EntryPointFact> point = entryPoint(check, overlay, entry.get(), kind);
        List<ObjectNode> written = new ArrayList<>();
        Edges edges = new Edges(check.sources.facts(), overlay, limits.skipDepth(), limits.searchNodes());
        SymbolId prev = entry.get();
        for (int i = 0; i < steps.size(); i++) {
            stepAt(check, "step " + (i + 1), overlay, steps.get(i), prev, edges).ifPresent(written::add);
            prev = steps.get(i).id();
        }
        if (!check.problems.isEmpty() || point.isEmpty() || written.size() != steps.size()) {
            return;
        }
        ObjectNode out = Json.MAPPER.createObjectNode();
        out.put("id", id);
        out.put("name", name.get());
        description.ifPresent(d -> out.put("description", d));
        question.ifPresent(q -> out.put("question", q));
        ObjectNode entryOut = out.putObject("entry");
        entryOut.put("kind", point.get().kind().name());
        entryOut.put("id", entry.get().value());
        entryOut.put("display", point.get().displayName());
        ArrayNode stepsOut = out.putArray("steps");
        written.forEach(stepsOut::add);
        out.put("at", overlay.hex());
        ObjectNode by = out.putObject("by");
        by.put("kind", check.context.job().isPresent() ? "agent" : "user");
        check.context.job().ifPresent(job -> by.put("session", job.value()));
        check.normalized = Optional.of(Json.MAPPER.writeValueAsString(out));
    }

    private static List<String> kinds() {
        return Arrays.stream(EntryPointKind.values()).map(Enum::name).toList();
    }

    private static Optional<Step> step(Check check, String label, JsonNode node) {
        Fields f = check.fields;
        var limits = check.sources.limits();
        if (!node.isObject()) {
            check.problems.add(label + " must be an object with id and edge");
            return Optional.empty();
        }
        int before = check.problems.size();
        f.onlyKeys(node, label, STEP_KEYS);
        Optional<SymbolId> id = f.symbol(node, "id", label + ": id", limits.identifier(), true);
        Optional<String> edge = f.oneOf(node, "edge", label + ": edge", Edges.KINDS, true);
        Optional<SymbolId> via = f.symbol(node, "via", label + ": via", limits.identifier(), false);
        Optional<String> note = f.text(node, "note", label + ": note", limits.flowNote(), false);
        OptionalInt line = f.line(node, "line", label + ": line", false);
        OptionalInt endLine = f.line(node, "endLine", label + ": endLine", false);
        Optional<RepoPath> file = f.path(node, "file", label + ": file", limits.identifier(), false);
        if (edge.isPresent() && edge.get().equals("via") && via.isEmpty() && check.problems.size() == before) {
            check.problems.add(label + ": a via edge names its wrapper in via");
        }
        if (edge.isPresent() && !edge.get().equals("via") && via.isPresent()) {
            check.problems.add(label + ": via is only for a via edge");
        }
        Optional<LineRange> lines = Optional.empty();
        if (endLine.isPresent() && line.isEmpty()) {
            check.problems.add(label + ": endLine needs line");
        } else if (line.isPresent()) {
            int end = endLine.orElse(line.getAsInt());
            if (end < line.getAsInt()) {
                check.problems.add(label + ": endLine " + end + " is before line " + line.getAsInt());
            } else {
                lines = Optional.of(LineRange.of(line.getAsInt(), end));
            }
        }
        if (check.problems.size() != before || id.isEmpty() || edge.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new Step(id.get(), edge.get(), via, note, lines, file));
    }

    /** The entry point, with a problem when the entry is not one in the module at the overlay commit. */
    private static Optional<EntryPointFact> entryPoint(
            Check check, CommitSha overlay, SymbolId entry, Optional<EntryPointKind> kind) {
        Optional<SymbolFact> fact = check.sources.facts().symbol(overlay, entry);
        if (fact.isEmpty()) {
            check.problems.add("entry: " + Fields.quote(entry) + " is not in the index at the overlay commit "
                    + overlay.shortHex() + ". A flow starts at code the overlay describes");
            return Optional.empty();
        }
        RepoPath file = fact.get().location().path();
        Optional<String> owner = check.sources.reader().moduleOf(file);
        if (owner.isEmpty() || !owner.get().equals(check.module)) {
            check.problems.add("entry: " + Fields.quote(entry) + " is in "
                    + owner.map(o -> "the overlay module " + Fields.quote(o)).orElse("no overlay module")
                    + ". A flow belongs to the module of its entry point");
            return Optional.empty();
        }
        List<EntryPointFact> points = check.sources.facts().entryPoints(overlay).stream()
                .filter(p -> p.symbol().equals(entry))
                .toList();
        if (points.isEmpty()) {
            check.problems.add("entry: " + Fields.quote(entry) + " is not an entry point at the overlay commit "
                    + overlay.shortHex() + ". A flow starts at an entry point");
            return Optional.empty();
        }
        Optional<EntryPointFact> point = kind.isEmpty()
                ? Optional.of(points.getFirst())
                : points.stream().filter(p -> p.kind() == kind.get()).findFirst();
        if (point.isEmpty()) {
            check.problems.add("entry: " + Fields.quote(entry) + " is an entry point of kind "
                    + points.stream().map(p -> p.kind().name()).distinct().toList() + ", not " + kind.get());
            return Optional.empty();
        }
        check.shown.put("entry", point.get().displayName());
        return point;
    }

    /** A step checked at the overlay commit, as written to the flow: file, edge, note and lines there. */
    private static Optional<ObjectNode> stepAt(
            Check check, String label, CommitSha overlay, Step step, SymbolId prev, Edges edges) {
        int before = check.problems.size();
        Optional<SymbolFact> fact = check.sources.facts().symbol(overlay, step.id());
        if (fact.isEmpty()) {
            check.problems.add(label + ": " + Fields.quote(step.id()) + " is not in the index at the overlay commit "
                    + overlay.shortHex() + ". Give the id of code the overlay describes");
            return Optional.empty();
        }
        RepoPath file = fact.get().location().path();
        if (step.file().isPresent() && !step.file().get().equals(file)) {
            check.problems.add(label + ": file " + Fields.quote(step.file().get()) + " is not where "
                    + step.id().simpleName() + " is declared at the overlay commit, " + Fields.quote(file));
        }
        step.via().ifPresent(via -> {
            if (check.sources.facts().symbol(overlay, via).isEmpty()) {
                check.problems.add(label + ": via " + Fields.quote(via) + " is not in the index at the overlay commit");
            }
        });
        if (check.problems.size() == before) {
            edges.check(prev, step.id(), step.edge(), step.via())
                    .ifPresent(why -> check.problems.add(label + ": the " + step.edge() + " edge from "
                            + prev.simpleName() + " to " + step.id().simpleName()
                            + " does not hold at the overlay commit " + overlay.shortHex() + ": " + why));
        }
        Optional<LineRange> lines = Optional.empty();
        if (step.lines().isPresent()) {
            Optional<MappedRange> mapped =
                    Cited.toOverlay(check, label, file, step.lines().get(), check.context.base(), "the PR base");
            if (mapped.isPresent()) {
                if (!mapped.get().path().equals(file)
                        || !fact.get()
                                .location()
                                .lines()
                                .contains(mapped.get().lines().start())
                        || !fact.get()
                                .location()
                                .lines()
                                .contains(mapped.get().lines().end())) {
                    check.problems.add(label + ": lines " + step.lines().get() + " are outside "
                            + step.id().simpleName() + " at the overlay commit, which spans "
                            + fact.get().location().lines());
                } else {
                    lines = Optional.of(mapped.get().lines());
                }
            }
        }
        if (check.problems.size() != before) {
            return Optional.empty();
        }
        ObjectNode out = Json.MAPPER.createObjectNode();
        out.put("id", step.id().value());
        out.put("file", "/" + file.value());
        out.put("edge", step.edge());
        step.via().ifPresent(via -> out.put("via", via.value()));
        step.note().ifPresent(note -> out.put("note", note));
        lines.ifPresent(range -> out.putArray("lines").add(range.start()).add(range.end()));
        return Optional.of(out);
    }

    /** Existing flows of the module with the same id, or the same question. */
    private static void conflicts(Check check, String id, Optional<String> question) {
        for (ExistingFlows.Flow existing : ExistingFlows.of(check.sources.checkout(), check.module)) {
            if (existing.id().equals(Optional.of(id))) {
                check.conflict("flow " + id, existing.json());
            } else if (question.isPresent()
                    && existing.question().isPresent()
                    && LearnValidator.sameQuestion(existing.question().get(), question.get())) {
                check.conflict(
                        "flow question " + Fields.quote(existing.question().get()), existing.json());
            }
        }
    }

    /** {@code FL-} and the first hex digits of the sha1 over the module, the entry id and the step ids (P4). */
    static String flowId(String module, SymbolId entry, List<SymbolId> steps) {
        StringBuilder text = new StringBuilder(module).append('\n').append(entry.value());
        for (SymbolId step : steps) {
            text.append('\n').append(step.value());
        }
        try {
            byte[] digest =
                    MessageDigest.getInstance("SHA-1").digest(text.toString().getBytes(StandardCharsets.UTF_8));
            return "FL-" + HexFormat.of().formatHex(digest).substring(0, ID_HEX);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
