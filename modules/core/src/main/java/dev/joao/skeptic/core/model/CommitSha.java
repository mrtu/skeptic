package dev.joao.skeptic.core.model;

import java.util.regex.Pattern;

/** A full git commit id: 40 lowercase hex characters. Abbreviated ids are rejected. */
public record CommitSha(String hex) {
    private static final Pattern HEX = Pattern.compile("[0-9a-f]{40}");

    public CommitSha {
        Checks.require(HEX.matcher(hex).matches(), "not a full lowercase commit sha: " + hex);
    }

    public static CommitSha of(String hex) {
        return new CommitSha(hex);
    }

    /** The first ten characters, for display and logs. */
    public String shortHex() {
        return hex.substring(0, 10);
    }

    @Override
    public String toString() {
        return hex;
    }
}
