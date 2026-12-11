package dev.joao.skeptic.workflows.analyse;

import dev.joao.skeptic.core.job.JobId;
import dev.joao.skeptic.core.job.JobType;
import dev.joao.skeptic.jobs.Job;
import dev.joao.skeptic.mcp.plan.PlanTools;
import dev.joao.skeptic.workflows.review.JobLookup;
import dev.joao.skeptic.workflows.review.ReviewParams;
import dev.joao.skeptic.workflows.text.UntrustedText;
import java.util.Optional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The user's own text for a review (UX §3.5): the REVIEW job's {@code params.context}, which {@code plan()} hands back
 * as {@code userContext} so the guidance survives a long session. Control, bidi and other format characters are
 * removed ({@link UntrustedText#strip}), the text trimmed and cut to {@value ReviewParams#CONTEXT_LIMIT} code points.
 * Absent for any other job, a job without one, or params that do not read.
 */
public final class ReviewContexts implements PlanTools.UserContexts {
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final JobLookup jobs;

    public ReviewContexts(JobLookup jobs) {
        this.jobs = jobs;
    }

    @Override
    public Optional<String> of(JobId job) {
        return jobs.find(job).filter(j -> j.type() == JobType.REVIEW).flatMap(ReviewContexts::context);
    }

    private static Optional<String> context(Job job) {
        if (job.params().isBlank()) {
            return Optional.empty();
        }
        JsonNode root;
        try {
            root = JSON.readTree(job.params());
        } catch (JacksonException e) {
            return Optional.empty();
        }
        JsonNode context = root == null ? null : root.get("context");
        if (context == null || !context.isString()) {
            return Optional.empty();
        }
        String cleaned =
                UntrustedText.cut(UntrustedText.strip(context.asString()).strip(), ReviewParams.CONTEXT_LIMIT);
        return cleaned.isEmpty() ? Optional.empty() : Optional.of(cleaned);
    }
}
