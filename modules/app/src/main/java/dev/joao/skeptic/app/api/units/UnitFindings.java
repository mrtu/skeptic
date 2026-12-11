package dev.joao.skeptic.app.api.units;

import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.plan.Plan;
import dev.joao.skeptic.core.plan.ReviewUnit;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.findings.anchors.DerivedAnchor;
import dev.joao.skeptic.findings.anchors.Heads;
import dev.joao.skeptic.findings.anchors.RemappedAnchor;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Joins a PR's open findings to the units of a plan when the plan is served, never stored: a unit holds a finding
 * when the finding's primary anchor, carried to the plan's head (a {@code BASE} anchor to the plan's merge-base),
 * overlaps one of the unit's symbols or hunks on the same side of the same file.
 *
 * <p>The symbols and hunks are read from the unit's bundle: a symbol's {@code startLine} to {@code endLine} on its
 * {@code side}, a hunk's head lines on the head side and its base lines on the base side. An anchor that can't be
 * carried to the plan's commits ({@code LOST}) is in no unit, rather than matched at lines that may hold other code.
 */
final class UnitFindings {

    /** The statuses of a finding still open: not yet written, open, or regressed. */
    static final Set<FindingStatus> OPEN = EnumSet.of(FindingStatus.DRAFT, FindingStatus.OPEN, FindingStatus.REGRESSED);

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final AnchorService anchors;

    UnitFindings(AnchorService anchors) {
        this.anchors = anchors;
    }

    /** Lines of one side of a file, both ends included. */
    record Span(RepoPath path, Side side, int start, int end) {
        boolean holds(Anchor anchor) {
            return anchor.path().equals(path)
                    && anchor.side() == side
                    && anchor.lines().start() <= end
                    && anchor.lines().end() >= start;
        }
    }

    /**
     * The keys of the open findings each unit holds, by unit id, in the order of {@code findings}. Every unit of the
     * plan has an entry.
     *
     * @param mergeBase the merge-base the plan was analysed against, where {@code BASE} anchors are carried
     */
    Map<String, List<FindingKey>> join(Plan plan, CommitSha mergeBase, List<FindingView> findings) {
        Map<FindingKey, Anchor> placed = placed(plan.head(), mergeBase, findings);
        Map<String, List<FindingKey>> joined = new LinkedHashMap<>();
        for (ReviewUnit unit : plan.units()) {
            List<Span> spans = spans(unit.bundleJson());
            List<FindingKey> keys = new ArrayList<>();
            placed.forEach((key, anchor) -> {
                if (spans.stream().anyMatch(s -> s.holds(anchor))) {
                    keys.add(key);
                }
            });
            joined.put(unit.id(), List.copyOf(keys));
        }
        return joined;
    }

    /** Each open finding's primary anchor at the plan's commits, in the order of {@code findings}. */
    private Map<FindingKey, Anchor> placed(CommitSha head, CommitSha mergeBase, List<FindingView> findings) {
        Map<FindingKey, Optional<Anchor>> primary = new LinkedHashMap<>();
        Map<FindingKey, List<Anchor>> toCarry = new LinkedHashMap<>();
        for (FindingView finding : findings) {
            if (!OPEN.contains(finding.status())) {
                continue;
            }
            Optional<Anchor> anchor = finding.anchors().stream()
                    .filter(a -> a.role() == AnchorRole.PRIMARY)
                    .findFirst();
            if (anchor.isEmpty()) {
                continue;
            }
            CommitSha target = anchor.get().side() == Side.HEAD ? head : mergeBase;
            if (anchor.get().commit().equals(target)) {
                primary.put(finding.key(), anchor);
            } else {
                primary.put(finding.key(), Optional.empty());
                toCarry.put(finding.key(), List.of(anchor.get()));
            }
        }
        if (!toCarry.isEmpty()) {
            anchors.remapAll(toCarry, new Heads(head, mergeBase))
                    .forEach((key, carried) -> primary.put(
                            key,
                            carried.stream()
                                    .findFirst()
                                    .flatMap(RemappedAnchor::after)
                                    .map(DerivedAnchor::anchor)));
        }
        Map<FindingKey, Anchor> placed = new LinkedHashMap<>();
        primary.forEach((key, anchor) -> anchor.ifPresent(a -> placed.put(key, a)));
        return placed;
    }

    /** The unit's symbols and hunks as spans, none for a bundle that can't be read. */
    static List<Span> spans(String bundleJson) {
        JsonNode bundle;
        try {
            bundle = JSON.readTree(bundleJson);
        } catch (JacksonException e) {
            return List.of();
        }
        List<Span> spans = new ArrayList<>();
        for (JsonNode symbol : bundle.path("symbols")) {
            Side side = "BASE".equals(symbol.path("side").asString("HEAD")) ? Side.BASE : Side.HEAD;
            span(
                    spans,
                    symbol.path("path"),
                    side,
                    symbol.path("startLine").asInt(0),
                    symbol.path("endLine").asInt(0));
        }
        for (JsonNode hunk : bundle.path("hunks")) {
            int headStart = hunk.path("headStart").asInt(0);
            int baseStart = hunk.path("baseStart").asInt(0);
            span(
                    spans,
                    hunk.path("path"),
                    Side.HEAD,
                    headStart,
                    headStart + hunk.path("headCount").asInt(0) - 1);
            span(
                    spans,
                    hunk.path("path"),
                    Side.BASE,
                    baseStart,
                    baseStart + hunk.path("baseCount").asInt(0) - 1);
        }
        return List.copyOf(spans);
    }

    /** Adds the span when it names a repository path and at least one line. */
    private static void span(List<Span> spans, JsonNode path, Side side, int start, int end) {
        if (!path.isString() || start < 1 || end < start) {
            return;
        }
        try {
            spans.add(new Span(RepoPath.of(path.asString()), side, start, end));
        } catch (IllegalArgumentException e) {
            // Not a repository path: no span
        }
    }
}
