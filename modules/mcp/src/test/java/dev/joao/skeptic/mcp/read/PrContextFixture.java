package dev.joao.skeptic.mcp.read;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.pr.CiCheck;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.ReviewThread;
import dev.joao.skeptic.core.pr.ThreadComment;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * {@code fixtures/mcp/pr_context_101.json}, a {@code pr_context.sh} output, turned into a {@link PrSnapshot} the way
 * WF-1's {@code SnapshotParser} does: CI {@code conclusion} kept as printed (upper case), an empty thread path as no
 * path, a null line as no line, positional thread ids.
 */
final class PrContextFixture {
    static final Instant SYNCED = Instant.parse("2026-12-01T10:00:00Z");

    private PrContextFixture() {}

    static PrSnapshot snapshot(CommitSha head, CommitSha mergeBase) {
        JsonNode root = read();
        PrNumber pr = PrNumber.of(root.path("pr").asInt());
        List<PrNumber> parents = new ArrayList<>();
        root.path("stack")
                .path("down")
                .forEach(n -> parents.add(PrNumber.of(n.path("number").asInt())));
        List<CiCheck> ci = new ArrayList<>();
        root.path("ci")
                .forEach(c -> ci.add(new CiCheck(
                        c.path("name").asString(), c.path("conclusion").asString(), List.of(), List.of())));
        List<ReviewThread> threads = new ArrayList<>();
        int index = 0;
        for (JsonNode t : root.path("review_threads")) {
            index++;
            String path = t.path("path").asString();
            threads.add(new ReviewThread(
                    "thread-" + index,
                    path.isEmpty() ? Optional.empty() : Optional.of(RepoPath.of(path)),
                    t.path("line").isIntegralNumber()
                            ? Optional.of(t.path("line").asInt())
                            : Optional.empty(),
                    t.path("resolved").asBoolean(false),
                    List.of(new ThreadComment(
                            t.path("author").asString(), t.path("snippet").asString(), SYNCED))));
        }
        String title = root.path("title").asString();
        String author = root.path("author").asString();
        String baseRef = root.path("base_ref").asString();
        PrContext context = new PrContext(
                pr,
                title,
                author,
                "",
                root.path("state").asString(),
                baseRef,
                mergeBase,
                parents,
                List.of(),
                ci,
                threads);
        return new PrSnapshot(
                pr, title, author, root.path("url").asString(), baseRef, head, mergeBase, mergeBase, SYNCED, context);
    }

    private static JsonNode read() {
        Path current = Path.of(".").toAbsolutePath().normalize();
        while (current != null) {
            Path candidate = current.resolve("fixtures/mcp/pr_context_101.json");
            if (Files.exists(candidate)) {
                try {
                    return new ObjectMapper().readTree(Files.readString(candidate));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
            current = current.getParent();
        }
        throw new AssertionError("fixtures/mcp/pr_context_101.json not found");
    }
}
