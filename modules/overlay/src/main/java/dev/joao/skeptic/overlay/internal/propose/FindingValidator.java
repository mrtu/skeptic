package dev.joao.skeptic.overlay.internal.propose;

import dev.joao.skeptic.core.git.LineMapper.MappedRange;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.overlay.read.ModuleOverlay;
import dev.joao.skeptic.overlay.read.OverlayEvidence;
import dev.joao.skeptic.overlay.read.OverlayFinding;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * An overlay finding (DESIGN §10): a pre-existing defect, every evidence line in the module, existing at the overlay
 * commit with the same text as at the PR base, a summary of at most 300 characters, the overlay's kinds, and no
 * duplicate of an open overlay finding on the same symbol. The per-job cap and duplicates within a job are the
 * store's.
 */
final class FindingValidator {
    static final Set<String> KEYS = Set.of("module", "kind", "severity", "summary", "evidence", "introduced");
    static final Set<String> EVIDENCE_KEYS = Set.of("path", "line", "side", "note");
    static final List<String> SEVERITIES = List.of("high", "medium", "low");

    private FindingValidator() {}

    static void validate(Check check, JsonNode payload) {
        Fields f = check.fields;
        f.onlyKeys(payload, "the finding", KEYS);
        Optional<String> kind = f.oneOf(payload, "kind", "kind", OverlayFinding.KINDS, true);
        Optional<String> severity = f.oneOf(payload, "severity", "severity", SEVERITIES, true);
        Optional<String> summary =
                f.text(payload, "summary", "summary", check.sources.limits().summary(), true);
        f.oneOf(payload, "introduced", "introduced", List.of("pre-existing"), false);
        List<String> evidence = new ArrayList<>();
        Set<SymbolId> symbols = new LinkedHashSet<>();
        boolean indexed =
                check.overlay().isPresent() && check.indexed("the duplicate check against open overlay findings");
        List<JsonNode> items = f.array(
                        payload,
                        "evidence",
                        "evidence",
                        1,
                        check.sources.limits().evidence())
                .orElse(List.of());
        for (int i = 0; i < items.size(); i++) {
            String label = "evidence " + (i + 1);
            Optional<MappedRange> at = evidence(check, label, items.get(i));
            at.ifPresent(range -> {
                evidence.add("/" + range.path().value() + ":" + range.lines());
                if (indexed) {
                    Cited.namedAt(
                                    check,
                                    check.overlay().orElseThrow(),
                                    range.path(),
                                    range.lines().start())
                            .ifPresent(symbols::add);
                }
            });
        }
        if (indexed && check.problems.isEmpty()) {
            duplicates(check, symbols);
        }
        if (check.overlay().isPresent()
                && check.problems.isEmpty()
                && kind.isPresent()
                && severity.isPresent()
                && summary.isPresent()) {
            ObjectNode row = Json.MAPPER.createObjectNode();
            row.put("kind", kind.get());
            row.put("severity", severity.get());
            row.put("summary", summary.get());
            ArrayNode ev = row.putArray("evidence");
            evidence.forEach(ev::add);
            ArrayNode ids = row.putArray("symbols");
            symbols.forEach(s -> ids.add(s.value()));
            check.normalized = Optional.of(Json.MAPPER.writeValueAsString(row));
        }
    }

    /** One evidence item carried to the overlay commit through the PR base. */
    private static Optional<MappedRange> evidence(Check check, String label, JsonNode item) {
        Fields f = check.fields;
        if (!item.isObject()) {
            check.problems.add(label + " must be an object with path and line");
            return Optional.empty();
        }
        f.onlyKeys(item, label, EVIDENCE_KEYS);
        Optional<RepoPath> path =
                f.path(item, "path", label + ": path", check.sources.limits().identifier(), true);
        OptionalInt line = f.line(item, "line", label + ": line", true);
        String side = f.oneOf(item, "side", label + ": side", List.of("BASE", "HEAD"), false)
                .orElse("BASE");
        f.text(item, "note", label + ": note", check.sources.limits().evidenceNote(), false);
        if (path.isEmpty() || line.isEmpty()) {
            return Optional.empty();
        }
        if (!inModule(check, label, path.get())) {
            return Optional.empty();
        }
        if (check.overlay().isEmpty()) {
            return Optional.empty();
        }
        LineRange cited = LineRange.line(line.getAsInt());
        CommitSha base = check.context.base();
        LineRange atBase = cited;
        if (side.equals("HEAD")) {
            if (!Cited.within(check, label, path.get(), cited, check.context.head(), "the PR head")) {
                return Optional.empty();
            }
            Optional<MappedRange> back = check.sources.lines().map(path.get(), cited, check.context.head(), base);
            if (back.isEmpty() || !back.get().path().equals(path.get())) {
                check.problems.add(label + ": line " + cited + " of " + Fields.quote(path.get()) + " at the PR head is"
                        + " code the PR changes, so the defect is not pre-existing. Report it with submit_finding");
                return Optional.empty();
            }
            atBase = back.get().lines();
        }
        return Cited.toOverlay(check, label, path.get(), atBase, base, "the PR base");
    }

    /** Whether the path belongs to the proposal's module, the one with the longest scope path prefix. */
    static boolean inModule(Check check, String label, RepoPath path) {
        Optional<String> owner = check.sources.reader().moduleOf(path);
        if (owner.isEmpty() || !owner.get().equals(check.module)) {
            check.problems.add(label + ": " + Fields.quote(path) + " belongs to "
                    + owner.map(o -> "the overlay module " + Fields.quote(o)).orElse("no overlay module")
                    + ", not " + Fields.quote(check.module) + ". Cite code in the module, or propose it there");
            return false;
        }
        return true;
    }

    /** A problem per open overlay finding, still valid at the overlay commit, on one of the symbols. */
    private static void duplicates(Check check, Set<SymbolId> symbols) {
        if (symbols.isEmpty()) {
            return;
        }
        CommitSha overlay = check.overlay().orElseThrow();
        for (String name : check.sources.reader().modules()) {
            Optional<ModuleOverlay> module = check.sources.reader().module(name, overlay);
            for (OverlayFinding existing :
                    module.map(ModuleOverlay::openFindings).orElse(List.of())) {
                if (existing.stale()) {
                    continue;
                }
                for (OverlayEvidence ev : existing.evidence()) {
                    Optional<SymbolId> on = Cited.namedAt(check, overlay, ev.file(), ev.line());
                    if (on.isPresent() && symbols.contains(on.get())) {
                        check.problems.add("duplicates the open overlay finding " + Fields.quote(existing.id())
                                + " in " + Fields.quote(name) + " on "
                                + on.get().simpleName() + ": "
                                + Fields.quote(existing.summary()) + ". Don't report it again");
                        break;
                    }
                }
            }
        }
    }
}
