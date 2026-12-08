package dev.joao.skeptic.index;

import java.util.regex.Pattern;

/**
 * The Immutables annotation processor jar, pinned by Skeptic's configuration and never taken from the indexed
 * commit's {@code maven_install.json}, because a PR controls that file (DESIGN §9.2). The jar is read from the Bazel
 * cache by its sha256 and checked against it before use.
 *
 * @param coordinate such as {@code org.immutables:value}
 * @param sha256 64 lower-case hex digits
 */
public record ImmutablesProcessor(String coordinate, String version, String sha256) {

    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    /** The version S1 and S1b verified on netspring. */
    public static final ImmutablesProcessor NETSPRING = new ImmutablesProcessor(
            "org.immutables:value", "2.10.1", "ee8d4eb211cb0625adac485b4f874ffff4f6e678008ea50263705212a574265c");

    public ImmutablesProcessor {
        if (!SHA256.matcher(sha256).matches()) {
            throw new IllegalArgumentException("sha256 must be 64 lower-case hex digits: " + sha256);
        }
    }

    /** The jar's link name, with the {@code .jar} extension javac and JDT expect. */
    public String jarName() {
        return coordinate.replaceAll("[^A-Za-z0-9.-]", "_") + "-" + version.replaceAll("[^A-Za-z0-9.-]", "_") + ".jar";
    }
}
