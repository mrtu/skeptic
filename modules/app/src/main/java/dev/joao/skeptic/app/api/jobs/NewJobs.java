package dev.joao.skeptic.app.api.jobs;

import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.pr.PrSnapshot;
import dev.joao.skeptic.core.pr.PrSnapshots;
import dev.joao.skeptic.jobs.EnqueueRequest;
import dev.joao.skeptic.jobs.JobPriority;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Turns the contract's {@code NewJob} into an {@link EnqueueRequest}. Params are written canonically (keys sorted at
 * every level), so the queue's deduplication on the params hash doesn't depend on key order.
 */
final class NewJobs {

    private static final JsonMapper CANONICAL = JsonMapper.builder()
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
            .build();
    private static final String SHA = "^[0-9a-f]{40}$";
    private static final Set<String> SYNC_KEYS = Set.of("baseRef", "stackParents", "oldBase", "oldHead");
    private static final String BRANCH = "^[A-Za-z0-9._/-]{1,200}$";
    /**
     * Jobs posted without {@code head} that are pinned to the PR's latest synced head when posted. Not a REVIEW (wave
     * UXb review, F25-7): one queued behind another review while a sync moved the head would pay for a review of the
     * old head, as a review has no HEAD_MOVED check. Its handler takes the latest synced head when it starts, and its
     * run records that head, which the review history pairs it by.
     */
    static final Set<JobType> PINNED_TO_LATEST = Set.of(JobType.CARRY_FORWARD);

    /** The longest REVIEW {@code context}, in characters after trimming (UX §3.5). */
    static final int CONTEXT_LIMIT = 2_000;

    private NewJobs() {}

    /** The contract's {@code NewJob}. */
    record NewJob(
            @Nullable JobType type,
            @Nullable Integer pr,
            @Nullable String head,
            @Nullable Map<String, Object> params) {}

    static EnqueueRequest toRequest(NewJob job, PrSnapshots snapshots) {
        JobType type = job.type();
        if (type == null) {
            throw ApiProblems.badRequest("type is required");
        }
        Integer pr = job.pr();
        if (pr != null && pr < 1) {
            throw ApiProblems.badRequest("pr must be at least 1");
        }
        String head = job.head();
        if (head != null && !head.matches(SHA)) {
            throw ApiProblems.badRequest("head must be a 40 character lower case hex commit SHA");
        }
        Map<String, Object> params = job.params() == null ? Map.of() : job.params();

        Map<String, Object> stored = switch (type) {
            case SYNC -> syncParams(pr, params, snapshots);
            case CARRY_FORWARD -> carryForwardParams(pr, params);
            case REVIEW -> reviewParams(params);
            default -> params;
        };
        if (head == null && PINNED_TO_LATEST.contains(type) && pr != null) {
            // The head the handler would take, recorded now, so the job names the head it carries to and
            // the history pairs it with the entry it writes (wave UXa review, UX3-1). A carry forward whose head
            // moves before it runs ends HEAD_MOVED rather than carry to a head the user did not see
            head = snapshots.latest(PrNumber.of(pr)).map(s -> s.head().hex()).orElse(null);
        }
        return new EnqueueRequest(
                type,
                pr == null ? OptionalInt.empty() : OptionalInt.of(pr),
                // The queue's head is not optional. Empty stands for "not known yet" and never leaves the API.
                head == null ? "" : head,
                canonical(stored),
                JobPriority.USER);
    }

    /**
     * What {@code SyncHandler} reads: the PR, its base branch and its stack parents. Both default to the latest
     * snapshot of the PR, then to {@code master} and no parents. {@code oldBase} and {@code oldHead}, given together,
     * name the previous review's {@code Base SHA} and {@code Reviewed at head} for the recorded
     * {@code rebase_check.sh}, when the review file is not in the reviews directory (X1).
     */
    private static Map<String, Object> syncParams(
            @Nullable Integer pr, Map<String, Object> params, PrSnapshots snapshots) {
        if (pr == null) {
            throw ApiProblems.badRequest("a SYNC job needs pr");
        }
        for (String key : params.keySet()) {
            if (!SYNC_KEYS.contains(key)) {
                throw ApiProblems.badRequest(
                        "unknown SYNC param " + key + ", expected baseRef, stackParents, oldBase or oldHead");
            }
        }
        Optional<PrSnapshot> latest = snapshots.latest(PrNumber.of(pr));

        Object baseRef = params.containsKey("baseRef")
                ? params.get("baseRef")
                : latest.map(PrSnapshot::baseRef).orElse("master");
        if (!(baseRef instanceof String ref) || !ref.matches(BRANCH) || ref.startsWith("-") || ref.contains("..")) {
            throw ApiProblems.badRequest("baseRef must be a branch name");
        }

        List<Integer> parents = new ArrayList<>();
        if (params.containsKey("stackParents")) {
            if (!(params.get("stackParents") instanceof List<?> list)) {
                throw ApiProblems.badRequest("stackParents must be an array of PR numbers");
            }
            for (Object parent : list) {
                if (!(parent instanceof Integer n) || n < 1) {
                    throw ApiProblems.badRequest("stackParents must be an array of PR numbers");
                }
                parents.add(n);
            }
        } else {
            latest.ifPresent(s -> s.context().stackParents().forEach(p -> parents.add(p.value())));
        }

        if (params.containsKey("oldBase") != params.containsKey("oldHead")) {
            throw ApiProblems.badRequest("oldBase and oldHead go together");
        }

        Map<String, Object> sync = new LinkedHashMap<>();
        sync.put("pr", pr);
        sync.put("baseRef", ref);
        sync.put("stackParents", parents);
        if (params.containsKey("oldBase")) {
            sync.put("oldBase", sha(params.get("oldBase"), "oldBase"));
            sync.put("oldHead", sha(params.get("oldHead"), "oldHead"));
        }
        return sync;
    }

    /**
     * A carry forward takes its from and to heads from the stored rebase verdict, never from the request (UX §3.3), so
     * it takes no params at all.
     */
    private static Map<String, Object> carryForwardParams(@Nullable Integer pr, Map<String, Object> params) {
        if (pr == null) {
            throw ApiProblems.badRequest("a CARRY_FORWARD job needs pr");
        }
        if (!params.isEmpty()) {
            throw ApiProblems.badRequest(
                    "a CARRY_FORWARD job takes no params, its heads come from the stored rebase verdict. Got "
                            + echoedKeys(params.keySet()));
        }
        return params;
    }

    /**
     * REVIEW params as given, except {@code context} (UX §3.5): a string of at most {@value #CONTEXT_LIMIT} characters
     * after trimming, stored trimmed so two reviews told the same thing deduplicate. A blank context is no context.
     * The review handler checks the other params.
     */
    private static Map<String, Object> reviewParams(Map<String, Object> params) {
        if (!params.containsKey("context")) {
            return params;
        }
        if (!(params.get("context") instanceof String text)) {
            throw ApiProblems.badRequest("context must be a string of at most 2,000 characters");
        }
        String trimmed = text.strip();
        int length = trimmed.codePointCount(0, trimmed.length());
        if (length > CONTEXT_LIMIT) {
            throw ApiProblems.badRequest("context must be at most 2,000 characters after trimming, it has " + length);
        }
        Map<String, Object> review = new LinkedHashMap<>(params);
        if (trimmed.isEmpty()) {
            review.remove("context");
        } else {
            review.put("context", trimmed);
        }
        return review;
    }

    /** The most param keys a refusal names, and the longest each may be: the keys are the client's. */
    static final int ECHOED_KEYS = 5;

    static final int ECHOED_KEY_LENGTH = 40;

    /**
     * Param keys as a refusal names them: sorted, at most {@link #ECHOED_KEYS}, each cut to
     * {@link #ECHOED_KEY_LENGTH} characters with only letters, digits, {@code _} and {@code -} kept, so untrusted
     * input is never echoed back whole (FIX-24's request).
     */
    static String echoedKeys(java.util.Set<String> keys) {
        java.util.List<String> sorted = new java.util.ArrayList<>(new java.util.TreeSet<>(keys));
        java.util.List<String> shown = sorted.stream()
                .limit(ECHOED_KEYS)
                .map(k -> {
                    String safe = k.replaceAll("[^A-Za-z0-9_-]", "?");
                    return safe.length() <= ECHOED_KEY_LENGTH ? safe : safe.substring(0, ECHOED_KEY_LENGTH) + "...";
                })
                .toList();
        String more = sorted.size() > ECHOED_KEYS ? " and " + (sorted.size() - ECHOED_KEYS) + " more" : "";
        return String.join(", ", shown) + more;
    }

    private static String sha(@Nullable Object value, String name) {
        if (!(value instanceof String sha) || !sha.matches(SHA)) {
            throw ApiProblems.badRequest(name + " must be a 40 character lower case hex commit SHA");
        }
        return sha;
    }

    static String canonical(Map<String, Object> params) {
        return CANONICAL.writeValueAsString(params);
    }
}
