package dev.joao.skeptic.workflows.text;

import dev.joao.skeptic.workflows.internal.trace.RunPaths;

/**
 * Hides credentials of the common shapes in free text from the agent's stream: an {@code Authorization} header, a
 * bearer token, a {@code token=} or {@code password=} value, GitHub, GitLab, Slack, AWS and API keys. The rules the
 * live trace's steps use, public so the app's trace endpoint hides the same (wave UXb review, F25-6). Best effort: a
 * secret of another shape can still show.
 */
public final class Credentials {

    /** What a hidden credential shows as. */
    public static final String REDACTED = RunPaths.REDACTED;

    private Credentials() {}

    /** The text with each credential's value replaced by {@link #REDACTED}, its name kept. */
    public static String hide(String text) {
        return RunPaths.secrets(text);
    }
}
