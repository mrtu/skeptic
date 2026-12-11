package dev.joao.skeptic.mcp.internal.submit;

import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.finding.AskResult;
import dev.joao.skeptic.core.finding.AskScope;
import dev.joao.skeptic.core.finding.AskSink;
import dev.joao.skeptic.core.finding.ProposalKind;
import dev.joao.skeptic.core.finding.ProposalSubmission;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.mcp.read.ToolHandler;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The handlers of {@code thread_reply} and the six {@code propose_*} tools (THR §2.3). Each is bound to one
 * {@link AskScope} when its registry is built and never reads a scope from the call: the {@link ReviewScope} the
 * registry passes is ignored, and no argument names a finding, PR or commit (the schemas forbid extra properties).
 *
 * <p>Anchors are checked as {@code submit_finding} checks them, against the scope's head and its merge-base: the
 * file exists at that side, the lines hold the quoted text, and binary files and files over 2 MiB are refused. Only
 * what passes reaches the {@link AskSink}, the one thing these handlers write to. A sink's refusal is a successful
 * call with {@code status: "rejected"} and its fix-it messages, as is an anchor that does not check.
 */
public final class AskHandlers {
    private AskHandlers() {}

    /** {@code thread_reply}: the agent's answer, stored by the sink as given. */
    public static ToolHandler reply(AskScope scope, AskSink sink, ObjectMapper mapper) {
        return (ignored, args) -> result(mapper, sink.reply(scope, Args.required(args, "text")));
    }

    /** The {@code propose_*} tool of {@code kind}. */
    public static ToolHandler propose(
            ProposalKind kind, AskScope scope, AskSink sink, GitObjects git, DiffSource diffs, ObjectMapper mapper) {
        return (ignored, args) -> {
            List<String> errors = new ArrayList<>();
            Optional<ProposalSubmission> proposal;
            try {
                proposal = parse(kind, args, new AnchorChecker(new ScopeFiles(git, diffs, scope.readScope())), errors);
            } catch (ScopeFiles.DiffUnavailable e) {
                return Results.unavailable();
            }
            if (proposal.isEmpty()) {
                return Results.rejected(mapper, errors);
            }
            return result(mapper, sink.propose(scope, proposal.get()));
        };
    }

    private static Optional<ProposalSubmission> parse(
            ProposalKind kind, JsonNode args, AnchorChecker anchors, List<String> errors) {
        String rationale = Args.required(args, "rationale");
        return switch (kind) {
            case TEXT -> {
                Map<ProposalSubmission.Field, String> fields = new EnumMap<>(ProposalSubmission.Field.class);
                for (ProposalSubmission.Field field : ProposalSubmission.Field.values()) {
                    Args.string(args.path("fields"), field.name().toLowerCase(Locale.ROOT))
                            .ifPresent(v -> fields.put(field, v));
                }
                yield Optional.of(new ProposalSubmission.Text(fields, rationale));
            }
            case SEVERITY -> {
                String to = Args.required(args, "to");
                Optional<Severity> severity = severity(to);
                if (severity.isEmpty()) {
                    errors.add("to " + Args.quote(to) + " is not blocker, warning, suggestion or nit");
                    yield Optional.empty();
                }
                yield Optional.of(new ProposalSubmission.SeverityChange(severity.get(), rationale));
            }
            case EVIDENCE -> {
                List<AnchorInput> resolved = new ArrayList<>();
                JsonNode list = args.path("anchors");
                for (int i = 0; i < list.size(); i++) {
                    anchors.anchor("anchor " + (i + 1), list.get(i), AnchorRole.RELATED, errors)
                            .ifPresent(resolved::add);
                }
                if (!errors.isEmpty()) {
                    yield Optional.empty();
                }
                yield Optional.of(new ProposalSubmission.Evidence(
                        resolved, Args.string(args, "what"), Args.string(args, "failure"), rationale));
            }
            case ANCHOR -> {
                Optional<AnchorInput> anchor =
                        anchors.anchor("anchor", args.path("anchor"), AnchorRole.PRIMARY, errors);
                if (anchor.isEmpty()) {
                    yield Optional.empty();
                }
                yield Optional.of(
                        new ProposalSubmission.Reanchor(anchor.get(), Args.required(args, "where"), rationale));
            }
            case VOID -> Optional.of(new ProposalSubmission.VoidFinding(Args.required(args, "reason"), rationale));
            case REOPEN -> Optional.of(new ProposalSubmission.Reopen(rationale));
        };
    }

    private static Optional<Severity> severity(String text) {
        return switch (text) {
            case "blocker" -> Optional.of(Severity.BLOCKER);
            case "warning" -> Optional.of(Severity.WARNING);
            case "suggestion" -> Optional.of(Severity.SUGGESTION);
            case "nit" -> Optional.of(Severity.NIT);
            default -> Optional.empty();
        };
    }

    /** {@code {status: accepted, id}} or {@code {status: rejected, errors}}, the ask tools' output schema. */
    static ToolResult result(ObjectMapper mapper, AskResult result) {
        return switch (result) {
            case AskResult.Accepted a ->
                ToolResult.success(mapper.createObjectNode()
                        .put("status", Results.ACCEPTED)
                        .put("id", a.id()));
            case AskResult.Rejected r -> {
                ObjectNode out = mapper.createObjectNode().put("status", Results.REJECTED);
                ArrayNode list = out.putArray("errors");
                r.errors().forEach(list::add);
                yield ToolResult.success(out);
            }
        };
    }
}
