package dev.joao.skeptic.app.api.units;

import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.GIT;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.GONE;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.SERVICE;
import static dev.joao.skeptic.app.api.prs.WorkspaceFixture.sha;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.api.prs.WorkspaceFixture;
import dev.joao.skeptic.core.finding.FindingOrigin;
import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.plan.Plan;
import dev.joao.skeptic.core.plan.ReviewUnit;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.findings.anchors.Heads;
import dev.joao.skeptic.findings.anchors.RemappedAnchor;
import dev.joao.skeptic.findings.anchors.WhereAnchors;
import dev.joao.skeptic.reviewfile.Finding;
import dev.joao.skeptic.reviewfile.LogEntry;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * The join of open findings to units over the workspace repository in memory. {@code SERVICE} at {@code head} has
 * line 5 changed and two lines added after line 20, and {@code head2} changes line 27 again. {@code GONE} is deleted.
 * Plans here are at {@code head}, against the merge-base {@code base}.
 */
class UnitFindingsTest {

    private static final PrNumber PR = PrNumber.of(8801);

    private final Recording anchors = new Recording(AnchorService.create(GIT, GIT, GIT));
    private final UnitFindings join = new UnitFindings(anchors);

    @Test
    void aFindingIsInTheUnitWhoseSymbolHoldsItsPrimaryAnchor() {
        Plan plan = plan(unit("U1", symbol(SERVICE, "HEAD", 1, 10)), unit("U2", symbol(SERVICE, "HEAD", 11, 15)));
        FindingView first = finding(1, FindingStatus.OPEN, anchor("head", SERVICE, Side.HEAD, 5, 5));
        FindingView last = finding(2, FindingStatus.OPEN, anchor("head", SERVICE, Side.HEAD, 10, 10));
        FindingView next = finding(3, FindingStatus.OPEN, anchor("head", SERVICE, Side.HEAD, 11, 11));
        FindingView across = finding(4, FindingStatus.OPEN, anchor("head", SERVICE, Side.HEAD, 9, 12));

        Map<String, List<FindingKey>> joined = join.join(plan, sha("base"), List.of(first, last, next, across));

        assertThat(joined.get("U1")).containsExactly(first.key(), last.key(), across.key());
        assertThat(joined.get("U2")).containsExactly(next.key(), across.key());
    }

    @Test
    void aHunkHoldsTheHeadLinesOnTheHeadSideAndTheBaseLinesOnTheBase() {
        // @@ -20,1 +20,3 @@: base line 20, head lines 20 to 22
        Plan plan = plan(unit("U1", hunk(SERVICE, 20, 1, 20, 3)));
        FindingView added = finding(1, FindingStatus.DRAFT, anchor("head", SERVICE, Side.HEAD, 22, 22));
        FindingView after = finding(2, FindingStatus.OPEN, anchor("head", SERVICE, Side.HEAD, 23, 23));
        FindingView before = finding(3, FindingStatus.OPEN, anchor("head", SERVICE, Side.HEAD, 19, 19));
        FindingView base = finding(4, FindingStatus.OPEN, anchor("base", SERVICE, Side.BASE, 20, 20));
        FindingView baseAfter = finding(5, FindingStatus.OPEN, anchor("base", SERVICE, Side.BASE, 21, 21));

        Map<String, List<FindingKey>> joined =
                join.join(plan, sha("base"), List.of(added, after, before, base, baseAfter));

        assertThat(joined.get("U1")).containsExactly(added.key(), base.key());
    }

    @Test
    void aHunkThatOnlyRemovesHoldsNoHeadLine() {
        // @@ -5,2 +4,0 @@: two base lines removed, none at the head
        Plan plan = plan(unit("U1", hunk(SERVICE, 5, 2, 4, 0)));
        FindingView atHead = finding(1, FindingStatus.OPEN, anchor("head", SERVICE, Side.HEAD, 4, 4));
        FindingView atHeadAfter = finding(2, FindingStatus.OPEN, anchor("head", SERVICE, Side.HEAD, 3, 3));
        FindingView atBase = finding(3, FindingStatus.OPEN, anchor("base", SERVICE, Side.BASE, 6, 6));

        assertThat(join.join(plan, sha("base"), List.of(atHead, atHeadAfter, atBase))
                        .get("U1"))
                .containsExactly(atBase.key());
    }

    @Test
    void aBaseSymbolHoldsOnlyBaseAnchorsOfItsFile() {
        Plan plan = plan(unit("U1", symbol(GONE, "BASE", 1, 5)), unit("U2", symbol(SERVICE, "BASE", 1, 5)));
        FindingView removed = finding(1, FindingStatus.OPEN, anchor("base", GONE, Side.BASE, 3, 3));
        FindingView headSide = finding(2, FindingStatus.OPEN, anchor("head", SERVICE, Side.HEAD, 3, 3));

        Map<String, List<FindingKey>> joined = join.join(plan, sha("base"), List.of(removed, headSide));

        assertThat(joined.get("U1")).containsExactly(removed.key());
        assertThat(joined.get("U2")).isEmpty();
    }

    @Test
    void onlyOpenFindingsJoin() {
        Plan plan = plan(unit("U1", symbol(SERVICE, "HEAD", 1, 10)));
        List<FindingView> all = new ArrayList<>();
        int n = 1;
        for (FindingStatus status : FindingStatus.values()) {
            all.add(finding(n++, status, anchor("head", SERVICE, Side.HEAD, 5, 5)));
        }

        List<FindingKey> joined = join.join(plan, sha("base"), all).get("U1");

        assertThat(joined)
                .containsExactlyElementsOf(all.stream()
                        .filter(f -> f.status() == FindingStatus.DRAFT
                                || f.status() == FindingStatus.OPEN
                                || f.status() == FindingStatus.REGRESSED)
                        .map(FindingView::key)
                        .toList());
        assertThat(joined).hasSize(3);
    }

    @Test
    void onlyThePrimaryAnchorCounts() {
        Plan plan = plan(unit("U1", symbol(SERVICE, "HEAD", 1, 10)));
        FindingView related = finding(
                1,
                FindingStatus.OPEN,
                anchor("head", SERVICE, Side.HEAD, 25, 25),
                anchor("head", SERVICE, Side.HEAD, 5, 5, AnchorRole.RELATED));
        FindingView relatedFirst = finding(
                2,
                FindingStatus.OPEN,
                anchor("head", SERVICE, Side.HEAD, 25, 25, AnchorRole.RELATED),
                anchor("head", SERVICE, Side.HEAD, 5, 5));
        FindingView onlyRelated =
                finding(3, FindingStatus.OPEN, anchor("head", SERVICE, Side.HEAD, 5, 5, AnchorRole.RELATED));

        assertThat(join.join(plan, sha("base"), List.of(related, relatedFirst, onlyRelated))
                        .get("U1"))
                .containsExactly(relatedFirst.key());
    }

    @Test
    void anAnchorAtAnotherHeadIsCarriedToThePlansHeadAndALostOneJoinsNoUnit() {
        // head2 changed line 27 again: line 10 is the same text at head, line 27 is not
        Plan plan = plan(unit("U1", symbol(SERVICE, "HEAD", 1, 32)));
        FindingView carried = finding(1, FindingStatus.OPEN, anchor("head2", SERVICE, Side.HEAD, 10, 10));
        FindingView lost = finding(2, FindingStatus.OPEN, anchor("head2", SERVICE, Side.HEAD, 27, 27));
        FindingView here = finding(3, FindingStatus.OPEN, anchor("head", SERVICE, Side.HEAD, 12, 12));
        FindingView atBase = finding(4, FindingStatus.OPEN, anchor("base", SERVICE, Side.BASE, 3, 3));

        Map<String, List<FindingKey>> joined = join.join(plan, sha("base"), List.of(carried, lost, here, atBase));

        assertThat(joined.get("U1")).containsExactly(carried.key(), here.key());
        assertThat(anchors.carried)
                .as("only anchors not at the plan's commits are carried, to the plan's head and merge-base")
                .containsExactly(Map.of(carried.key(), carried.anchors(), lost.key(), lost.anchors()));
        assertThat(anchors.to).containsExactly(new Heads(sha("head"), sha("base")));
    }

    @Test
    void nothingIsCarriedWhenEveryAnchorIsAtThePlansCommits() {
        Plan plan = plan(unit("U1", symbol(SERVICE, "HEAD", 1, 10)));
        FindingView head = finding(1, FindingStatus.OPEN, anchor("head", SERVICE, Side.HEAD, 5, 5));
        FindingView base = finding(2, FindingStatus.OPEN, anchor("base", GONE, Side.BASE, 2, 2));

        join.join(plan, sha("base"), List.of(head, base));

        assertThat(anchors.carried).isEmpty();
    }

    @Test
    void everyUnitHasAnEntryAndUnreadableBundlesHoldNothing() {
        Plan plan = plan(
                unit("U1", "{\"id\":\"U1\",\"kind\":\"FILES\",\"hunks\":[]}"),
                unit("U2", "not json"),
                unit("U3", "[]"),
                unit(
                        "U4",
                        "{\"symbols\":[{\"path\":\"../x\",\"startLine\":1,\"endLine\":9},"
                                + "{\"path\":7,\"startLine\":1,\"endLine\":9},{\"path\":\"" + SERVICE
                                + "\",\"startLine\":0,\"endLine\":9}],\"hunks\":[]}"));
        FindingView finding = finding(1, FindingStatus.OPEN, anchor("head", SERVICE, Side.HEAD, 1, 1));

        Map<String, List<FindingKey>> joined = join.join(plan, sha("base"), List.of(finding));

        assertThat(joined).containsOnlyKeys("U1", "U2", "U3", "U4");
        assertThat(joined.values()).allSatisfy(keys -> assertThat(keys).isEmpty());
    }

    @Test
    void aSymbolWithoutASideIsOnTheHeadSide() {
        Plan plan = plan(unit(
                "U1", "{\"symbols\":[{\"path\":\"" + SERVICE + "\",\"startLine\":1,\"endLine\":9}],\"hunks\":[]}"));
        FindingView head = finding(1, FindingStatus.OPEN, anchor("head", SERVICE, Side.HEAD, 3, 3));
        FindingView base = finding(2, FindingStatus.OPEN, anchor("base", SERVICE, Side.BASE, 3, 3));

        assertThat(join.join(plan, sha("base"), List.of(head, base)).get("U1")).containsExactly(head.key());
    }

    // ------------------------------------------------------------------ fixtures

    static Plan plan(ReviewUnit... units) {
        return new Plan(PR, sha("head"), List.of(units), List.of(), List.of());
    }

    static ReviewUnit unit(String id, String bundleJson) {
        return new ReviewUnit(
                id, Integer.parseInt(id.substring(1)), 1.0, "Unit " + id, List.of(), List.of(), List.of(), bundleJson);
    }

    static String symbol(String path, String side, int start, int end) {
        return "{\"symbols\":[{\"id\":\"a.Service#run()\",\"kind\":\"METHOD\",\"changeKinds\":[\"body\"],\"path\":\""
                + path + "\",\"startLine\":" + start + ",\"endLine\":" + end + ",\"side\":\"" + side
                + "\"}],\"hunks\":[]}";
    }

    static String hunk(String path, int baseStart, int baseCount, int headStart, int headCount) {
        return "{\"symbols\":[],\"hunks\":[{\"path\":\"" + path + "\",\"header\":\"@@ -" + baseStart + "," + baseCount
                + " +" + headStart + "," + headCount + " @@\",\"baseStart\":" + baseStart + ",\"baseCount\":"
                + baseCount + ",\"headStart\":" + headStart + ",\"headCount\":" + headCount + ",\"lines\":[]}]}";
    }

    static FindingKey key(int n) {
        return FindingKey.of(String.format("01JF%022d", n));
    }

    static FindingView finding(int n, FindingStatus status, Anchor... anchors) {
        return new FindingView(
                key(n),
                PR,
                Optional.empty(),
                Severity.WARNING,
                "Finding " + n,
                Optional.empty(),
                FindingOrigin.SUBMISSION,
                status,
                List.of(anchors),
                List.of());
    }

    static Anchor anchor(String commit, String path, Side side, int start, int end) {
        return anchor(commit, path, side, start, end, AnchorRole.PRIMARY);
    }

    /** An anchor quoting the lines as they are at the commit, so it can be carried. */
    static Anchor anchor(String commit, String path, Side side, int start, int end, AnchorRole role) {
        List<String> lines = new ArrayList<>();
        for (int line = start; line <= end; line++) {
            lines.add(WorkspaceFixture.line(commit, path, line));
        }
        return new Anchor(
                sha(commit),
                RepoPath.of(path),
                side,
                LineRange.of(start, end),
                sha256(String.join("\n", lines)),
                role,
                false);
    }

    static String sha256(String text) {
        try {
            return HexFormat.of()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The real service, recording what it was asked to carry and where. */
    static final class Recording implements AnchorService {
        final AnchorService real;
        final List<Map<FindingKey, List<Anchor>>> carried = new ArrayList<>();
        final List<Heads> to = new ArrayList<>();

        Recording(AnchorService real) {
            this.real = real;
        }

        @Override
        public WhereAnchors anchorFromFile(
                Finding finding, List<LogEntry> log, Optional<Finding> previous, Heads current) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<LogEntry> lastChange(Finding finding, List<LogEntry> log, Optional<Finding> previous) {
            throw new UnsupportedOperationException();
        }

        @Override
        public RemappedAnchor remap(Anchor anchor, Heads to) {
            throw new UnsupportedOperationException("the join carries every anchor in one call");
        }

        @Override
        @SuppressWarnings("unchecked")
        public <K> Map<K, List<RemappedAnchor>> remapAll(Map<K, List<Anchor>> anchors, Heads to) {
            carried.add((Map<FindingKey, List<Anchor>>) (Map<?, ?>) Map.copyOf(anchors));
            this.to.add(to);
            return real.remapAll(anchors, to);
        }
    }
}
