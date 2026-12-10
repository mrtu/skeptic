package dev.joao.skeptic.analyse.internal.changes;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.joao.skeptic.core.model.RepoPath;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class GlobTest {
    @ParameterizedTest
    @CsvSource({
        "BUILD, BUILD, true",
        "BUILD, polymon/BUILD, true",
        "BUILD, polymon/BUILD.bazel, false",
        "*.bzl, tools/defs.bzl, true",
        "*.bzl, tools/defs.bzlx, false",
        "*Test.java, a/b/FooTest.java, true",
        "*Test.java, a/b/FooTest.javax, false",
        "firewatch/**, firewatch/src/a.ts, true",
        "firewatch/**, polymon/firewatch/a.ts, false",
        "**/dao/**, dao/A.java, true",
        "**/dao/**, polymon/x/dao/A.java, true",
        "**/dao/**, polymon/daos/A.java, false",
        "polymon/*.java, polymon/A.java, true",
        "polymon/*.java, polymon/x/A.java, false",
        "a/?.md, a/b.md, true",
        "a/?.md, a/bc.md, false",
        "V[0-9]*__*.sql, V12__x.sql, true",
        "V[0-9]*__*.sql, Vx__x.sql, false",
        "a.b, a.b, true",
        "a.b, axb, false",
        "**, any/path/at/all, true"
    })
    void matches(String glob, String path, boolean expected) {
        assertThat(Glob.of(glob).matches(RepoPath.of(path))).isEqualTo(expected);
        assertThat(Glob.of(glob)).hasToString(glob);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "/abs/*", "a[", "a[b", "a[!b]", "a[]]"})
    void refusesWhatItCannotMatch(String glob) {
        assertThatThrownBy(() -> Glob.of(glob)).isInstanceOf(IllegalArgumentException.class);
    }
}
