package dev.joao.skeptic.workflows.internal.sync;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.pr.CiCheck;
import dev.joao.skeptic.core.pr.PrContext;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.ReviewThread;
import dev.joao.skeptic.core.pr.ThreadComment;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Parses the output of {@code pr_context.sh <N> --json --linear} into a {@link PrSnapshot}.
 *
 * <p>The skill's keys are snake_case: {@code pr}, {@code title}, {@code url}, {@code author}, {@code state},
 * {@code base_ref}, {@code stack.down[].number}, {@code review_threads[]} ({@code resolved}, {@code author},
 * {@code path}, {@code line}, {@code snippet}), {@code ci[]} ({@code name}, {@code conclusion}) and
 * {@code linear_ids} and {@code body}. Threads carry only the first comment's snippet and no id, so ids are positional
 * and the comment time is the sync time.
 *
 * <p>The body is the PR description as its author wrote it: untrusted text, kept as given (markup, bidi controls and
 * line ends included) and cut at {@link #BODY_MAX_CODE_POINTS} code points with a note saying so (DESIGN §11.4). Skill
 * versions before 2026-12-11 print no {@code body}, which reads as an empty one.
 */
public final class SnapshotParser {

    /** The most code points of a PR body kept, the note on a cut one included: 64 KiB. */
    public static final int BODY_MAX_CODE_POINTS = 64 * 1024;

    /** Ends a body cut at {@link #BODY_MAX_CODE_POINTS}. */
    static final String BODY_CUT_NOTE = "\n\n[Skeptic cut this description at 64 KiB. Read the rest on GitHub.]";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private SnapshotParser() {}

    /**
     * Parses the script's JSON for the job's PR.
     *
     * @param expectedPr the job's PR: a snapshot of another PR is refused (W5)
     * @param expectedBaseRef the base branch whose tip the refs stage pinned: a PR based elsewhere is refused (W4),
     *     since its merge-base, diff and facts would cover the wrong range
     */
    public static PrSnapshot parse(
            String json,
            PrNumber expectedPr,
            String expectedBaseRef,
            CommitSha head,
            CommitSha baseTip,
            CommitSha mergeBase,
            Instant syncedAt) {
        JsonNode root;
        try {
            root = MAPPER.readTree(json);
        } catch (JacksonException e) {
            throw new InfrastructureException("pr_context.sh printed invalid JSON", e);
        }
        if (root == null || !root.isObject() || !root.path("pr").isIntegralNumber()) {
            throw new InfrastructureException("pr_context.sh JSON has no pr number");
        }

        PrNumber pr = PrNumber.of(root.path("pr").asInt());
        if (!pr.equals(expectedPr)) {
            throw new InfrastructureException(
                    "pr_context.sh described PR " + pr.value() + ", but the job syncs PR " + expectedPr.value());
        }
        String title = text(root, "title");
        String author = text(root, "author");
        String url = text(root, "url");
        String baseRef = required(root, "base_ref");
        if (!baseRef.equals(expectedBaseRef)) {
            throw new InfrastructureException("PR " + pr.value() + " is based on '" + baseRef
                    + "', but the sync pinned '" + expectedBaseRef + "'. Sync again with baseRef " + baseRef);
        }

        List<PrNumber> stackParents = new ArrayList<>();
        for (JsonNode item : root.path("stack").path("down")) {
            if (item.path("number").isIntegralNumber()) {
                stackParents.add(PrNumber.of(item.path("number").asInt()));
            }
        }

        List<CiCheck> ci = new ArrayList<>();
        for (JsonNode check : root.path("ci")) {
            ci.add(new CiCheck(text(check, "name"), text(check, "conclusion"), List.of(), List.of()));
        }

        List<ReviewThread> threads = new ArrayList<>();
        int index = 0;
        for (JsonNode thread : root.path("review_threads")) {
            index++;
            String path = text(thread, "path");
            Optional<Integer> line = thread.path("line").isIntegralNumber()
                    ? Optional.of(thread.path("line").asInt())
                    : Optional.empty();
            threads.add(new ReviewThread(
                    "thread-" + index,
                    path.isEmpty() ? Optional.empty() : Optional.of(RepoPath.of(path)),
                    line,
                    thread.path("resolved").asBoolean(false),
                    List.of(new ThreadComment(text(thread, "author"), text(thread, "snippet"), syncedAt))));
        }

        List<String> linearIds = new ArrayList<>();
        for (JsonNode id : root.path("linear_ids")) {
            if (id.isString()) {
                linearIds.add(id.asString());
            }
        }

        PrContext context = new PrContext(
                pr,
                title,
                author,
                body(root),
                text(root, "state"),
                baseRef,
                mergeBase,
                stackParents,
                linearIds,
                ci,
                threads);
        return new PrSnapshot(pr, title, author, url, baseRef, head, mergeBase, baseTip, syncedAt, context);
    }

    /** The PR body, bounded: a longer one keeps its first code points and ends with {@link #BODY_CUT_NOTE}. */
    static String body(JsonNode root) {
        String body = text(root, "body");
        if (body.codePointCount(0, body.length()) <= BODY_MAX_CODE_POINTS) {
            return body;
        }
        int keep = BODY_MAX_CODE_POINTS - BODY_CUT_NOTE.codePointCount(0, BODY_CUT_NOTE.length());
        return body.substring(0, body.offsetByCodePoints(0, keep)) + BODY_CUT_NOTE;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isString() ? value.asString() : "";
    }

    private static String required(JsonNode node, String field) {
        String value = text(node, field);
        if (value.isEmpty()) {
            throw new InfrastructureException("pr_context.sh JSON has no " + field);
        }
        return value;
    }
}
