package dev.joao.skeptic.app.api.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.OptionalInt;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** X4-2: the replay shim's logs, read as the untrusted files they are. */
class ReplayLogsTest {

    @TempDir
    Path run;

    @Test
    void readsMissesAndRepeatsAsTheShimWritesThem() throws IOException {
        Path tmp = Files.createDirectories(run.resolve("work/tmp"));
        Files.writeString(tmp.resolve("replay-misses.jsonl"), """
                {"cli":"gh","argv":["pr","view","1","--json","<b>body</b>"],"key":"k1"}
                {"cli":"linear","argv":[],"key":"k2"}
                """);
        Files.writeString(
                tmp.resolve("replay-repeats.jsonl"),
                "{\"cli\":\"gh\",\"argv\":[\"api\",\"x\"],\"key\":\"k\",\"call\":3,\"replayedDupIndex\":1}\n");

        ReplayLogs.Logs logs = ReplayLogs.read(run);

        assertThat(logs.misses())
                .containsExactly(
                        new ReplayLogs.Call(
                                "gh",
                                List.of("pr", "view", "1", "--json", "<b>body</b>"),
                                OptionalInt.empty(),
                                OptionalInt.empty()),
                        new ReplayLogs.Call("linear", List.of(), OptionalInt.empty(), OptionalInt.empty()));
        assertThat(logs.repeats())
                .containsExactly(new ReplayLogs.Call("gh", List.of("api", "x"), OptionalInt.of(3), OptionalInt.of(1)));
        assertThat(logs.truncated()).isFalse();
    }

    @Test
    void noFilesAreEmptyLogs() {
        assertThat(ReplayLogs.read(run)).isEqualTo(new ReplayLogs.Logs(List.of(), List.of(), false));
        assertThat(ReplayLogs.read(run.resolve("gone"))).isEqualTo(new ReplayLogs.Logs(List.of(), List.of(), false));
    }

    @Test
    void linesThatAreNotRecordsAreSkipped() throws IOException {
        Path tmp = Files.createDirectories(run.resolve("work/tmp"));
        Files.writeString(tmp.resolve("replay-misses.jsonl"), """
                not json
                []
                {"cli":7,"argv":[]}
                {"cli":"gh","argv":"pr view"}
                {"cli":"gh","argv":[1,2]}
                {"cli":"gh","argv":["ok"]}
                """);
        assertThat(ReplayLogs.read(run).misses())
                .extracting(ReplayLogs.Call::argv)
                .containsExactly(List.of("ok"));
    }

    @Test
    void aLinkTheAgentPlantedIsNotFollowed(@TempDir Path elsewhere) throws IOException {
        Path secret = Files.writeString(elsewhere.resolve("secret.jsonl"), "{\"cli\":\"secret\",\"argv\":[]}\n");
        Files.createDirectories(elsewhere.resolve("tmp"));
        Files.copy(secret, elsewhere.resolve("tmp/replay-misses.jsonl"));

        // The file is a link
        Path tmp = Files.createDirectories(run.resolve("work/tmp"));
        Files.createSymbolicLink(tmp.resolve("replay-misses.jsonl"), secret);
        assertThat(ReplayLogs.read(run).misses()).isEmpty();

        // A directory on the way is a link
        Files.delete(tmp.resolve("replay-misses.jsonl"));
        Files.delete(tmp);
        Files.createSymbolicLink(tmp, elsewhere.resolve("tmp"));
        assertThat(ReplayLogs.read(run).misses()).isEmpty();
    }

    @Test
    void aLogIsCutAtTheLimits() throws IOException {
        Path tmp = Files.createDirectories(run.resolve("work/tmp"));
        String line = "{\"cli\":\"gh\",\"argv\":[\"" + "a".repeat(ReplayLogs.MAX_ARG_CHARS + 10) + "\"]}\n";
        Files.writeString(tmp.resolve("replay-repeats.jsonl"), line);
        ReplayLogs.Logs one = ReplayLogs.read(run);
        assertThat(one.repeats().getFirst().argv().getFirst())
                .hasSize(ReplayLogs.MAX_ARG_CHARS + 3)
                .endsWith("...");
        assertThat(one.truncated()).isFalse();

        Files.writeString(
                tmp.resolve("replay-misses.jsonl"),
                "{\"cli\":\"gh\",\"argv\":[]}\n".repeat(ReplayLogs.MAX_ENTRIES + 1));
        ReplayLogs.Logs many = ReplayLogs.read(run);
        assertThat(many.misses()).hasSize(ReplayLogs.MAX_ENTRIES);
        assertThat(many.truncated()).isTrue();

        // Past the byte cap: the last, cut line is not a record
        String big = "{\"cli\":\"gh\",\"argv\":[\"" + "b".repeat(5000) + "\"]}\n";
        Files.writeString(tmp.resolve("replay-misses.jsonl"), big.repeat(ReplayLogs.MAX_BYTES / big.length() + 2));
        ReplayLogs.Logs large = ReplayLogs.read(run);
        assertThat(large.truncated()).isTrue();
        assertThat(large.misses()).hasSize(ReplayLogs.MAX_BYTES / big.length());
    }
}
