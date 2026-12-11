package dev.joao.skeptic.ai.rundir;

import dev.joao.skeptic.core.finding.FindingStatus;
import dev.joao.skeptic.core.model.AnchorRole;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.FindingKey;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.core.model.Side;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * What an ask run directory is built from (THR §2.2): the finding, its thread and the review file, which the builder
 * writes into {@code work/context/} as data, and the MCP endpoint with the job's ask token. Every text in it but the
 * request's is untrusted: the builder quotes it in fences and the addendum calls it data. Code around the anchors is
 * read from git by the builder, at the commits the job pinned.
 *
 * @param pr the finding's PR
 * @param head the PR head the job pinned
 * @param base the merge-base of {@code head}
 * @param runRoot {@code ~/.skeptic/runs/<job-id>}, absolute
 * @param mcpUrl Skeptic's MCP endpoint
 * @param mcpToken the job's ask token, scoped to this finding. Written to {@code control/mcp.json} only
 * @param finding the finding the thread is about
 * @param thread the thread, ending with the user's message to answer
 * @param reviewFile the PR's review file, copied byte for byte to {@code context/review.md}. Empty when the PR has
 *     none
 */
public record AskSpec(
        PrNumber pr,
        CommitSha head,
        CommitSha base,
        Path runRoot,
        String mcpUrl,
        String mcpToken,
        Finding finding,
        Conversation thread,
        Optional<Path> reviewFile) {
    public AskSpec {
        if (!runRoot.isAbsolute()) {
            throw new IllegalArgumentException("runRoot must be absolute: " + runRoot);
        }
        if (reviewFile.isPresent() && !reviewFile.get().isAbsolute()) {
            throw new IllegalArgumentException("reviewFile must be absolute: " + reviewFile.get());
        }
        if (mcpUrl.isBlank() || mcpToken.isBlank()) {
            throw new IllegalArgumentException("an ask needs its MCP endpoint and token");
        }
    }

    /**
     * The finding as Skeptic holds it. {@code title}, the field values and {@code changes} are untrusted.
     *
     * @param fileId the id in the review file, empty for a draft not numbered yet
     * @param fields the skill's fields in file order ({@code Where}, {@code What}, {@code Failure}, {@code Rule}...)
     * @param anchors its anchors, at the commits they were recorded at
     * @param changes what changed since it was made, one line each, oldest first
     */
    public record Finding(
            FindingKey key,
            Optional<FindingFileId> fileId,
            Severity severity,
            FindingStatus status,
            String title,
            List<Field> fields,
            List<Anchor> anchors,
            List<String> changes) {
        public Finding {
            fields = List.copyOf(fields);
            anchors = List.copyOf(anchors);
            changes = List.copyOf(changes);
        }
    }

    /** One field of the finding, such as {@code What}. Both are untrusted. */
    public record Field(String name, String value) {}

    /**
     * An anchor of the finding. {@code code.md} shows its lines with the lines around them when {@code commit} is the
     * job's head or base, else says to read it with the tools.
     *
     * @param state where it stands at the job's head, such as {@code UNCHANGED} or {@code MOVED}, when known
     */
    public record Anchor(
            AnchorRole role, Side side, RepoPath path, LineRange lines, CommitSha commit, Optional<String> state) {}

    /**
     * The thread, oldest first. The builder keeps the latest messages that fit {@code context/thread.md}'s bounds and
     * counts the rest.
     *
     * @param earlier the messages before the request, oldest first
     * @param notShown how many older messages the caller left out of {@code earlier}
     * @param request the user's message the job answers
     */
    public record Conversation(List<Message> earlier, int notShown, Message request) {
        public Conversation {
            earlier = List.copyOf(earlier);
            if (notShown < 0) {
                throw new IllegalArgumentException("notShown must not be negative: " + notShown);
            }
            if (request.author() != Author.USER) {
                throw new IllegalArgumentException("the request is a user's message, not " + request.author());
            }
        }
    }

    /** Who wrote a message (THR §1). */
    public enum Author {
        USER,
        AGENT,
        SYSTEM
    }

    /**
     * One thread message.
     *
     * @param by the user's name, for a {@code USER} message
     * @param context material the user pasted with the message, quoted as data
     */
    public record Message(
            String id, Author author, Optional<String> by, Instant at, String text, Optional<String> context) {}
}
