package dev.joao.skeptic.findings.annotation;

import dev.joao.skeptic.core.annotation.AnnotationQuery;
import dev.joao.skeptic.core.finding.FindingQuery;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.FindingView;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.Disposition;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Side;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.findings.internal.AnchorRows;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * A repository in memory for the findings module's providers. {@code head} changes line 5 of {@code A}. {@code head2}
 * adds two lines at the top of {@code A}, so lines move down by two, and rewrites line 8 of {@code B}. {@code B} is
 * deleted at {@code head3}.
 */
final class AnnotationFixture {

    static final String A = "src/main/java/a/A.java";
    static final String B = "src/main/java/a/B.java";
    static final PrNumber PR = PrNumber.of(42);

    static final InMemoryGit GIT = InMemoryGit.of(spec());
    static final AnchorService ANCHORS = AnchorService.create(GIT, GIT, GIT);

    private AnnotationFixture() {}

    static CommitSha sha(String name) {
        return GIT.sha(name);
    }

    static AnnotationQuery at(String head) {
        return AnnotationQuery.all(PR, sha(head), sha("base"));
    }

    /** An anchor on lines of a file at a commit, hashed as the store hashes them. */
    static Anchor anchor(String commit, String path, Side side, int start, int end, AnchorRole role) {
        String text = new String(GIT.blob(sha(commit), RepoPath.of(path)).orElseThrow(), StandardCharsets.UTF_8);
        String quoted = String.join("\n", List.of(text.split("\n", -1)).subList(start - 1, end));
        return new Anchor(
                sha(commit), RepoPath.of(path), side, LineRange.of(start, end), AnchorRows.sha256(quoted), role, false);
    }

    /** A query port over fixed findings. */
    static FindingQuery findings(List<FindingView> views) {
        return new FindingQuery() {
            @Override
            public List<FindingView> findings(PrNumber pr) {
                return views.stream().filter(v -> v.pr().equals(pr)).toList();
            }

            @Override
            public Optional<FindingView> finding(FindingKey key) {
                return views.stream().filter(v -> v.key().equals(key)).findFirst();
            }

            @Override
            public List<FindingSubmission> submissions(JobId job) {
                return List.of();
            }

            @Override
            public Map<FindingFileId, FindingView> pendingDecisions(PrNumber pr) {
                return Map.of();
            }

            @Override
            public Map<FindingFileId, Disposition> latestDispositions(PrNumber pr) {
                return Map.of();
            }
        };
    }

    private static String lines(String prefix, int n) {
        return IntStream.rangeClosed(1, n)
                .mapToObj(i -> prefix + " line " + i + "\n")
                .collect(Collectors.joining());
    }

    private static RepoSpec spec() {
        String a = lines("a", 20);
        String b = lines("b", 12);
        String aHead = a.replace("a line 5\n", "a changed 5\n");
        String aHead2 = "a top 1\na top 2\n" + aHead;
        String bHead2 = b.replace("b line 8\n", "b rewritten 8\n");
        List<String> none = new ArrayList<>();
        return RepoSpec.builder()
                .commit("base", none, Map.of(A, a, B, b))
                .commit("head", List.of("base"), Map.of(A, aHead, B, b))
                .commit("head2", List.of("head"), Map.of(A, aHead2, B, bHead2))
                .commit("head3", List.of("head2"), Map.of(A, aHead2))
                .build();
    }
}
