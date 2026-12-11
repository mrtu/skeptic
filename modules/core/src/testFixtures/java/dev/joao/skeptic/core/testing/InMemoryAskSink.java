package dev.joao.skeptic.core.testing;

import dev.joao.skeptic.core.finding.AnchorInput;
import dev.joao.skeptic.core.finding.AskResult;
import dev.joao.skeptic.core.finding.AskScope;
import dev.joao.skeptic.core.finding.AskSink;
import dev.joao.skeptic.core.finding.ProposalKind;
import dev.joao.skeptic.core.finding.ProposalSubmission;
import dev.joao.skeptic.core.finding.SealedAsk;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.FindingKey;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@link AskSink} in memory. Every finding is open unless {@link #closed} says otherwise. It checks the rules of
 * {@code AskSinkContract} and, like the real sink, refuses field markers and finding ids of other PRs, but knows no
 * finding's state beyond open or closed.
 */
public final class InMemoryAskSink implements AskSink {
    private static final Pattern FIELD_MARKER = Pattern.compile("\\*\\*[A-Za-z][A-Za-z ]*:\\*\\*");
    private static final Pattern FINDING_ID = Pattern.compile("\\b([0-9]+)-[BWSN][1-9][0-9]*\\b");

    private final UlidGenerator ids;
    private final Set<FindingKey> closed = new HashSet<>();
    private final Map<JobId, SealedAsk.Reply> replies = new HashMap<>();
    private final Map<JobId, List<Stored>> proposals = new LinkedHashMap<>();
    private final Map<JobId, SealedAsk> sealed = new HashMap<>();

    /** A proposal as stored, with the scope it was made in. */
    public record Stored(String id, AskScope scope, ProposalSubmission proposal) {}

    public InMemoryAskSink(UlidGenerator ids) {
        this.ids = ids;
    }

    /** Marks a finding closed (fixed, not relevant or voided), so it takes a reopen and no void. */
    public synchronized InMemoryAskSink closed(FindingKey finding) {
        closed.add(finding);
        return this;
    }

    @Override
    public synchronized AskResult reply(AskScope scope, String text) {
        List<String> errors = new ArrayList<>();
        refuseSealed(scope.job(), errors);
        if (text.isBlank()) {
            errors.add("the reply is blank: answer the user's latest message");
        } else if (codePoints(text) > MAX_REPLY) {
            errors.add("the reply has " + codePoints(text) + " characters, the most is " + MAX_REPLY);
        }
        if (!errors.isEmpty()) {
            return new AskResult.Rejected(errors);
        }
        String id = ids.next();
        replies.put(scope.job(), new SealedAsk.Reply(id, clean(text)));
        return new AskResult.Accepted(id);
    }

    @Override
    public synchronized AskResult propose(AskScope scope, ProposalSubmission proposal) {
        List<String> errors = new ArrayList<>();
        refuseSealed(scope.job(), errors);
        List<Stored> made = proposals.getOrDefault(scope.job(), List.of());
        if (made.size() >= MAX_PROPOSALS_PER_JOB) {
            errors.add("this reply has " + MAX_PROPOSALS_PER_JOB + " proposals already, the most one reply may make");
        }
        if (made.stream().anyMatch(s -> s.proposal().kind() == proposal.kind())) {
            errors.add("this reply has a " + proposal.kind().tool() + " proposal already, one of each kind");
        }
        if (proposal.rationale().isBlank()) {
            errors.add("rationale is blank: say why the finding should change");
        } else if (codePoints(proposal.rationale()) > MAX_RATIONALE) {
            errors.add(
                    "rationale has " + codePoints(proposal.rationale()) + " characters, the most is " + MAX_RATIONALE);
        }
        boolean isClosed = closed.contains(scope.finding());
        switch (proposal) {
            case ProposalSubmission.Text t -> {
                if (t.fields().isEmpty()) {
                    errors.add("fields is empty: give at least one of title, where, what, failure and rule");
                }
                t.fields()
                        .forEach((field, value) -> line(
                                field.name().toLowerCase(java.util.Locale.ROOT),
                                value,
                                field == ProposalSubmission.Field.TITLE ? MAX_TITLE : MAX_FIELD,
                                scope,
                                errors));
            }
            case ProposalSubmission.SeverityChange _ -> {}
            case ProposalSubmission.Evidence e -> {
                if (e.anchors().isEmpty() || e.anchors().size() > MAX_EVIDENCE_ANCHORS) {
                    errors.add("anchors has " + e.anchors().size() + " entries, give 1 to " + MAX_EVIDENCE_ANCHORS);
                }
                for (AnchorInput anchor : e.anchors()) {
                    if (anchor.role() != AnchorRole.RELATED) {
                        errors.add("evidence anchors are related, " + anchor.path() + " is " + anchor.role());
                    }
                }
                e.what().ifPresent(v -> line("what", v, MAX_FIELD, scope, errors));
                e.failure().ifPresent(v -> line("failure", v, MAX_FIELD, scope, errors));
            }
            case ProposalSubmission.Reanchor r -> {
                if (r.anchor().role() != AnchorRole.PRIMARY) {
                    errors.add("the new anchor is the primary one, not "
                            + r.anchor().role());
                }
                line("where", r.where(), MAX_FIELD, scope, errors);
            }
            case ProposalSubmission.VoidFinding v -> {
                if (isClosed) {
                    errors.add("the finding is closed already: nothing to void");
                }
                line("reason", v.reason(), MAX_VOID_REASON, scope, errors);
            }
            case ProposalSubmission.Reopen _ -> {
                if (!isClosed) {
                    errors.add("the finding is open: only a closed finding can be reopened");
                }
            }
        }
        if (!errors.isEmpty()) {
            return new AskResult.Rejected(errors);
        }
        String id = ids.next();
        proposals.computeIfAbsent(scope.job(), j -> new ArrayList<>()).add(new Stored(id, scope, proposal));
        return new AskResult.Accepted(id);
    }

    @Override
    public synchronized SealedAsk seal(JobId job) {
        return sealed.computeIfAbsent(
                job,
                j -> new SealedAsk(
                        j,
                        Optional.ofNullable(replies.get(j)),
                        proposals.getOrDefault(j, List.of()).stream()
                                .map(s -> new SealedAsk.Proposed(
                                        s.id(), s.proposal().kind()))
                                .toList()));
    }

    /** Every accepted proposal of a job, oldest first. */
    public synchronized List<Stored> proposals(JobId job) {
        return List.copyOf(proposals.getOrDefault(job, List.of()));
    }

    /** The job's current reply, sealed or not. */
    public synchronized Optional<SealedAsk.Reply> reply(JobId job) {
        return Optional.ofNullable(replies.get(job));
    }

    /** The kinds a job has proposed, in order. */
    public synchronized List<ProposalKind> kinds(JobId job) {
        return proposals(job).stream().map(s -> s.proposal().kind()).toList();
    }

    private void refuseSealed(JobId job, List<String> errors) {
        if (sealed.containsKey(job)) {
            errors.add("this reply has ended: nothing more can be added to it");
        }
    }

    private static void line(String name, String value, int max, AskScope scope, List<String> errors) {
        if (value.isBlank()) {
            errors.add(name + " is blank");
        }
        if (value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0) {
            errors.add(name + " has a line break: it is one line of the review file");
        }
        if (codePoints(value) > max) {
            errors.add(name + " has " + codePoints(value) + " characters, the most is " + max);
        }
        if (FIELD_MARKER.matcher(value).find()) {
            errors.add(name + " has a field marker such as **Status:**: write the text only");
        }
        Matcher m = FINDING_ID.matcher(value);
        while (m.find()) {
            if (!m.group(1).equals(String.valueOf(scope.pr().value()))) {
                errors.add(name + " names " + m.group() + ", a finding of another PR");
            }
        }
    }

    private static int codePoints(String s) {
        return s.codePointCount(0, s.length());
    }

    /** Control characters removed, line breaks and tabs kept. */
    private static String clean(String s) {
        StringBuilder out = new StringBuilder(s.length());
        s.codePoints()
                .filter(c -> c == '\n' || c == '\t' || !Character.isISOControl(c))
                .forEach(out::appendCodePoint);
        return out.toString();
    }
}
