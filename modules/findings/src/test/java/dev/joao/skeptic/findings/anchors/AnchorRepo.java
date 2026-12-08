package dev.joao.skeptic.findings.anchors;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.RepoSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * The repository the anchor tests run on.
 *
 * <ul>
 *   <li>{@code m0}: the merge-base.
 *   <li>{@code h1}: the PR's first head. Edits both {@code Calculator.java}, appends to {@code User.java}, deletes
 *       {@code Old.java}, adds {@code Thing.java}, {@code Bare.txt} with no final newline and an empty {@code Empty.txt}. {@code docs/Guide.md} is unchanged context.
 *   <li>{@code h2}: the next head. Three lines inserted at the top of {@code User.java}, line 7 of the core
 *       {@code Calculator.java} edited, {@code Thing.java} renamed to {@code Renamed.java}.
 *   <li>{@code m1}, {@code r1}: a newer master and {@code h1} rebased onto it, for a base side that moves.
 * </ul>
 */
final class AnchorRepo {
    static final String CORE = "src/core/Calculator.java";
    static final String UTIL = "src/util/Calculator.java";
    static final String USER = "src/model/User.java";
    static final String OLD = "src/gone/Old.java";
    static final String THING = "src/new/Thing.java";
    static final String RENAMED = "src/new/Renamed.java";
    static final String GUIDE = "docs/Guide.md";
    static final String MASTER_ONLY = "src/master/Extra.java";
    static final String BARE = "src/text/Bare.txt";
    static final String EMPTY = "src/text/Empty.txt";

    private AnchorRepo() {}

    static String lines(String prefix, int count) {
        return IntStream.rangeClosed(1, count).mapToObj(i -> prefix + i + "\n").collect(Collectors.joining());
    }

    static String replaceLine(String content, int line, String text) {
        List<String> ls = new ArrayList<>(List.of(content.split("\n")));
        ls.set(line - 1, text);
        return String.join("\n", ls) + "\n";
    }

    static RepoSpec.Builder spec() {
        String core0 = lines("core", 10);
        String user0 = lines("user", 20);
        String old0 = lines("old", 5);
        String core1 = replaceLine(core0, 5, "core5 changed");
        String user1 = user0 + "user21\n";
        String thing = lines("thing", 8);
        return RepoSpec.builder()
                .commit(
                        "m0",
                        List.of(),
                        Map.of(CORE, core0, UTIL, lines("util", 10), USER, user0, OLD, old0, GUIDE, lines("guide", 3)))
                .change(
                        "h1-tmp",
                        "m0",
                        Map.of(
                                CORE,
                                core1,
                                UTIL,
                                replaceLine(lines("util", 10), 2, "util2 changed"),
                                USER,
                                user1,
                                THING,
                                thing,
                                BARE,
                                "a\nb\nc",
                                EMPTY,
                                ""))
                .without("h1", "h1-tmp", OLD)
                .change(
                        "h2-tmp",
                        "h1",
                        Map.of(USER, "top1\ntop2\ntop3\n" + user1, CORE, replaceLine(core1, 7, "core7 edited")))
                .rename("h2", "h2-tmp", THING, RENAMED, thing)
                .change("m1", "m0", Map.of(MASTER_ONLY, "extra\n", OLD, "intro\n" + old0))
                .change("r1-tmp", "m1", Map.of(CORE, core1, USER, user1, THING, thing))
                .without("r1", "r1-tmp", OLD);
    }

    static InMemoryGit git() {
        return InMemoryGit.of(spec().build());
    }

    /** The repository with a ref named after each short sha, as {@code git rev-parse} resolves them. */
    static InMemoryGit gitWithShortShas(int length) {
        InMemoryGit plain = git();
        RepoSpec.Builder spec = spec();
        plain.shas().forEach((name, sha) -> spec.ref(sha.hex().substring(0, length), name));
        return InMemoryGit.of(spec.build());
    }

    static CommitSha sha(InMemoryGit git, String name) {
        return git.sha(name);
    }
}
