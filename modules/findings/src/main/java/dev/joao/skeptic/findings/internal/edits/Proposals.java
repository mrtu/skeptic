package dev.joao.skeptic.findings.internal.edits;

import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.ProposalKind;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.edits.EditId;
import dev.joao.skeptic.findings.edits.EditKind;
import dev.joao.skeptic.findings.edits.EditPayload;
import dev.joao.skeptic.findings.edits.PendingEdits;
import dev.joao.skeptic.findings.edits.Proposal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** What a proposal is, the rules its fields meet, and its basis as stored ({@code pending_edit.basis_json}). */
public final class Proposals {
    private static final ObjectMapper JSON = new ObjectMapper();

    private Proposals() {}

    /** The {@code propose_*} tool that makes an edit of this payload, empty for an add or an accept. */
    public static Optional<ProposalKind> kind(EditPayload payload) {
        return switch (payload) {
            case EditPayload.Text t when t.primary().isPresent() -> Optional.of(ProposalKind.ANCHOR);
            case EditPayload.Text t when !t.anchors().isEmpty() -> Optional.of(ProposalKind.EVIDENCE);
            case EditPayload.Text t -> Optional.of(ProposalKind.TEXT);
            case EditPayload.SeverityChange s -> Optional.of(ProposalKind.SEVERITY);
            case EditPayload.VoidFinding v -> Optional.of(ProposalKind.VOID);
            case EditPayload.Accept a when a.reopens().isPresent() -> Optional.of(ProposalKind.REOPEN);
            case EditPayload.Accept a -> Optional.empty();
            case EditPayload.Add a -> Optional.empty();
        };
    }

    /** The payload with every value stripped of surrounding white space, as a user's edit is. */
    static EditPayload stripped(EditPayload payload) {
        return switch (payload) {
            case EditPayload.Text t ->
                new EditPayload.Text(
                        t.title().map(String::strip),
                        t.where().map(String::strip),
                        t.what().map(String::strip),
                        t.failure().map(String::strip),
                        t.rule().map(String::strip),
                        t.anchors());
            case EditPayload.VoidFinding v ->
                new EditPayload.VoidFinding(v.reason().strip());
            case EditPayload.Accept a ->
                new EditPayload.Accept(a.text(), a.reopens().map(String::strip));
            default -> payload;
        };
    }

    /** The rules a user's edit of the same kind meets: one line, no field markers, the limits. */
    static void checkFields(EditPayload payload, List<String> problems) {
        switch (payload) {
            case EditPayload.Text t -> {
                t.title().ifPresent(v -> HumanText.checkLine("the title", v, PendingEdits.TITLE_MAX, problems));
                t.where().ifPresent(v -> HumanText.checkField("Where", v, problems));
                t.what().ifPresent(v -> HumanText.checkField("What", v, problems));
                t.failure().ifPresent(v -> HumanText.checkField("Failure", v, problems));
                t.rule().ifPresent(v -> HumanText.checkField("Rule", v, problems));
            }
            case EditPayload.VoidFinding v ->
                HumanText.checkLine("the reason", v.reason(), PendingEdits.REASON_MAX, problems);
            case EditPayload.Accept a ->
                a.reopens()
                        .ifPresent(
                                r -> HumanText.checkLine("the reopen's reason", r, PendingEdits.REASON_MAX, problems));
            default -> {}
        }
    }

    /** The text the payload would write into the review file, for the check of the finding ids it names. */
    static List<String> texts(EditPayload payload) {
        List<String> out = new ArrayList<>();
        switch (payload) {
            case EditPayload.Text t -> {
                t.title().ifPresent(out::add);
                t.where().ifPresent(out::add);
                t.what().ifPresent(out::add);
                t.failure().ifPresent(out::add);
                t.rule().ifPresent(out::add);
            }
            case EditPayload.VoidFinding v -> out.add(v.reason());
            case EditPayload.Accept a -> a.reopens().ifPresent(out::add);
            default -> {}
        }
        return out;
    }

    static String encode(Proposal.Basis basis) {
        ObjectNode root = JSON.createObjectNode();
        root.put("status", basis.status().name());
        root.put("severity", basis.severity().name());
        basis.blockSha256().ifPresent(h -> root.put("block", h));
        var pending = root.putArray("pending");
        for (Proposal.PendingRef ref : basis.pending()) {
            pending.addObject()
                    .put("id", ref.id().value())
                    .put("kind", ref.kind().name());
        }
        return JSON.writeValueAsString(root);
    }

    static Proposal.Basis decode(@Nullable String json) {
        if (json == null) {
            throw new IllegalStateException("a proposal has no basis");
        }
        JsonNode root = JSON.readTree(json);
        List<Proposal.PendingRef> pending = new ArrayList<>();
        for (JsonNode n : root.path("pending")) {
            pending.add(new Proposal.PendingRef(
                    EditId.of(n.get("id").asString()),
                    EditKind.valueOf(n.get("kind").asString())));
        }
        JsonNode block = root.get("block");
        return new Proposal.Basis(
                FindingStatus.valueOf(root.get("status").asString()),
                Severity.valueOf(root.get("severity").asString()),
                block == null || block.isNull() ? Optional.empty() : Optional.of(block.asString()),
                pending);
    }

    /**
     * What changed between {@code then} and {@code now} that bears on a proposal of {@code kind}: the status, the
     * severity, the review file's text of the finding, or the pending edits of the same kind (finding-threads §3.1).
     */
    static List<String> changedSince(Proposal.Basis then, Proposal.Basis now, EditKind kind) {
        List<String> out = new ArrayList<>();
        if (then.status() != now.status()) {
            out.add("it was " + word(then.status().name()) + ", it is "
                    + word(now.status().name()));
        }
        if (then.severity() != now.severity()) {
            out.add("its severity was " + word(then.severity().name()) + ", it is "
                    + word(now.severity().name()));
        }
        if (!then.blockSha256().equals(now.blockSha256())) {
            out.add("its text in the review file changed");
        }
        Set<EditId> before = ids(then, kind);
        Set<EditId> after = ids(now, kind);
        if (!after.containsAll(before)) {
            out.add("the pending " + word(kind.name()) + " edit it was proposed over is gone");
        }
        if (!before.containsAll(after)) {
            out.add("a " + word(kind.name()) + " edit was made since");
        }
        return out;
    }

    private static Set<EditId> ids(Proposal.Basis basis, EditKind kind) {
        return basis.pending().stream()
                .filter(r -> r.kind() == kind)
                .map(Proposal.PendingRef::id)
                .collect(Collectors.toSet());
    }

    private static String word(String name) {
        return name.toLowerCase(Locale.ROOT).replace('_', ' ');
    }
}
