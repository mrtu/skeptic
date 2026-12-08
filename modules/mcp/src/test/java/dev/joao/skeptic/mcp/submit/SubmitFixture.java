package dev.joao.skeptic.mcp.submit;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.finding.DispositionSubmission;
import dev.joao.skeptic.core.finding.FindingSubmission;
import dev.joao.skeptic.core.finding.HintSubmission;
import dev.joao.skeptic.core.finding.ReviewScope;
import dev.joao.skeptic.core.finding.SubmissionResult;
import dev.joao.skeptic.core.finding.SubmissionSink;
import dev.joao.skeptic.core.git.BlameLine;
import dev.joao.skeptic.core.git.DiffSource;
import dev.joao.skeptic.core.git.GitObjects;
import dev.joao.skeptic.core.git.GrepMatch;
import dev.joao.skeptic.core.git.LogEntry;
import dev.joao.skeptic.core.git.PrDiff;
import dev.joao.skeptic.core.id.UlidGenerator;
import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.overlay.OverlayProposal;
import dev.joao.skeptic.core.overlay.ProposalResult;
import dev.joao.skeptic.core.overlay.ProposalSink;
import dev.joao.skeptic.core.testing.InMemoryFindings;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.InMemoryProposals;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import dev.joao.skeptic.mcp.internal.read.ToolRegistryImpl;
import dev.joao.skeptic.mcp.read.ToolRegistry;
import dev.joao.skeptic.mcp.read.ToolResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A PR 101 over a small repository, with the submission tools registered against recording sinks and git.
 *
 * <p>{@code src/Svc.java} changes line 3 from {@code int b} to {@code long b}. {@code src/New.java} is added and
 * {@code src/Old.java} deleted. {@code src/Grow.java} only gains a line 3. {@code src/Crlf.txt} has CRLF line endings and {@code bin/blob.bin} is binary.
 * The previous review had {@code 101-B1} and {@code 101-W2}.
 */
final class SubmitFixture {
    static final PrNumber PR = PrNumber.of(101);
    static final FindingFileId B1 = new FindingFileId(PR, Severity.BLOCKER, 1);
    static final FindingFileId W2 = new FindingFileId(PR, Severity.WARNING, 2);
    static final FindingFileId W1_NEW = new FindingFileId(PR, Severity.WARNING, 1);

    static final String SVC_BASE = "class Svc {\n  int a;\n  int b;\n  void run() {\n    a = b;\n  }\n}\n";
    static final String SVC_HEAD = "class Svc {\n  int a;\n  long b;\n  void run() {\n    a = b;\n  }\n}\n";

    /** One byte over the 2 MiB anchor limit, the same at both sides. */
    static final String HUGE = "x".repeat(2 * 1024 * 1024 + 1);

    final ObjectMapper mapper = new ObjectMapper();
    final InMemoryGit inner = InMemoryGit.of(RepoSpec.builder()
            .commit(
                    "base",
                    List.of(),
                    Map.of(
                            "src/Svc.java", SVC_BASE,
                            "src/Old.java", "class Old {}\n",
                            "src/Crlf.txt", "one\r\ntwo\r\n",
                            "bin/blob.bin", "a\0b",
                            "gen/Huge.txt", HUGE,
                            "src/Grow.java", "a\nb\n"))
            .commit(
                    "head",
                    List.of("base"),
                    Map.of(
                            "src/Svc.java", SVC_HEAD,
                            "src/New.java", "class New {}\n",
                            "src/Crlf.txt", "one\r\ntwo\r\n",
                            "bin/blob.bin", "a\0b",
                            "gen/Huge.txt", HUGE,
                            "src/Grow.java", "a\nb\nc\n"))
            .build());
    final RecordingGit git = new RecordingGit(inner);
    final InMemoryFindings findings =
            new InMemoryFindings(inner, inner, new UlidGenerator(new MutableClock(), new Random(1)));
    final RecordingSubmissions submissions = new RecordingSubmissions(findings);
    final InMemoryProposals proposalStore = new InMemoryProposals(Set.of("polymon"));
    final RecordingProposals proposals = new RecordingProposals(proposalStore);
    final ReviewScope scope = new ReviewScope(
            JobId.of("01JDTEST00000000000000000A"), PR, inner.sha("base"), inner.sha("head"), Set.of(B1, W2));

    ToolRegistry registry(boolean overlayTools) {
        ToolRegistry registry = new ToolRegistryImpl();
        SubmitTools.register(registry, submissions, proposals, git, git, mapper, overlayTools);
        return registry;
    }

    ObjectNode anchor(String side, String path, int start, int end, String quoted, String role) {
        return mapper.createObjectNode()
                .put("side", side)
                .put("path", path)
                .put("start", start)
                .put("end", end)
                .put("quoted", quoted)
                .put("role", role);
    }

    ObjectNode primary(int line, String quoted) {
        return anchor("HEAD", "src/Svc.java", line, line, quoted, "primary");
    }

    /** A valid submission: 101-W1, a warning on the changed line 3 at HEAD, with one flow step. */
    ObjectNode finding() {
        ObjectNode args = mapper.createObjectNode()
                .put("id", "101-W1")
                .put("severity", "warning")
                .put("title", "b overflows")
                .put("introduced", "introduced");
        args.putArray("anchors").add(primary(3, "  long b;"));
        args.putArray("flow")
                .addObject()
                .put("path", "src/Svc.java")
                .put("line", 5)
                .put("note", "read here");
        return args;
    }

    static ArrayNode array(ObjectNode node, String field) {
        return (ArrayNode) node.get(field);
    }

    /** The output of a call that reached the handler, which is always a JSON object. */
    static JsonNode out(ToolResult result) {
        assertThat(result.error()).as("tool error").isEmpty();
        return result.data().orElseThrow();
    }

    static List<String> errors(ToolResult result) {
        JsonNode out = out(result);
        assertThat(out.path("status").asString()).isEqualTo("rejected");
        List<String> list = new ArrayList<>();
        out.path("errors").forEach(e -> list.add(e.asString()));
        return list;
    }

    static List<String> reasons(ToolResult result) {
        JsonNode out = out(result);
        assertThat(out.path("status").asString()).isEqualTo("rejected");
        List<String> list = new ArrayList<>();
        out.path("reasons").forEach(e -> list.add(e.asString()));
        return list;
    }

    /** Records every call and hands it to the in-memory sink. */
    static final class RecordingSubmissions implements SubmissionSink {
        final SubmissionSink delegate;
        final List<Object> calls = new ArrayList<>();

        RecordingSubmissions(SubmissionSink delegate) {
            this.delegate = delegate;
        }

        @Override
        public SubmissionResult submitFinding(ReviewScope scope, FindingSubmission submission) {
            calls.add(submission);
            return delegate.submitFinding(scope, submission);
        }

        @Override
        public SubmissionResult submitDisposition(ReviewScope scope, DispositionSubmission submission) {
            calls.add(submission);
            return delegate.submitDisposition(scope, submission);
        }

        @Override
        public SubmissionResult submitHint(ReviewScope scope, HintSubmission submission) {
            calls.add(submission);
            return delegate.submitHint(scope, submission);
        }

        @Override
        public int discardDrafts(dev.joao.skeptic.core.job.JobId job) {
            return delegate.discardDrafts(job);
        }
    }

    static final class RecordingProposals implements ProposalSink {
        final ProposalSink delegate;
        final List<OverlayProposal> calls = new ArrayList<>();

        RecordingProposals(ProposalSink delegate) {
            this.delegate = delegate;
        }

        @Override
        public ProposalResult propose(ReviewScope scope, OverlayProposal proposal) {
            calls.add(proposal);
            return delegate.propose(scope, proposal);
        }
    }

    /** Records the name of every git port method called, and the path for {@code blob}. */
    static class RecordingGit implements GitObjects, DiffSource {
        final InMemoryGit delegate;
        final List<String> calls = new ArrayList<>();

        RecordingGit(InMemoryGit delegate) {
            this.delegate = delegate;
        }

        @Override
        public Optional<byte[]> blob(CommitSha commit, RepoPath path) {
            calls.add("blob " + path);
            return delegate.blob(commit, path);
        }

        @Override
        public Optional<CommitSha> resolve(String ref) {
            calls.add("resolve");
            return delegate.resolve(ref);
        }

        @Override
        public Optional<CommitSha> mergeBase(CommitSha a, CommitSha b) {
            calls.add("mergeBase");
            return delegate.mergeBase(a, b);
        }

        @Override
        public List<RepoPath> files(CommitSha commit, String glob) {
            calls.add("files");
            return delegate.files(commit, glob);
        }

        @Override
        public boolean isAncestor(CommitSha ancestor, CommitSha descendant) {
            calls.add("isAncestor");
            return delegate.isAncestor(ancestor, descendant);
        }

        @Override
        public List<GrepMatch> grep(CommitSha commit, String pattern, String pathGlob, int limit) {
            calls.add("grep");
            return delegate.grep(commit, pattern, pathGlob, limit);
        }

        @Override
        public List<LogEntry> log(CommitSha commit, RepoPath path, int limit) {
            calls.add("log");
            return delegate.log(commit, path, limit);
        }

        @Override
        public List<BlameLine> blame(CommitSha commit, RepoPath path, LineRange lines) {
            calls.add("blame");
            return delegate.blame(commit, path, lines);
        }

        @Override
        public PrDiff diff(CommitSha base, CommitSha head) {
            calls.add("diff");
            return delegate.diff(base, head);
        }
    }
}
