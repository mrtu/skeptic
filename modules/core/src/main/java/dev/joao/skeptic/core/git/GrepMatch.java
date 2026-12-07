package dev.joao.skeptic.core.git;

import dev.joao.skeptic.core.model.RepoPath;

/**
 * A match from {@code git grep}.
 *
 * @param path file path
 * @param line 1-based line number
 * @param text matched line text: the first {@link #MAX_TEXT_BYTES} bytes of the line, decoded as UTF-8, without a
 *     character cut in two at the end
 */
public record GrepMatch(RepoPath path, int line, String text) {
    /** 4 KiB, so one minified line cannot make a match huge. */
    public static final int MAX_TEXT_BYTES = 4096;
}
