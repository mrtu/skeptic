package dev.joao.skeptic.app.wiring;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import dev.joao.skeptic.cli.ProcessRunners;
import dev.joao.skeptic.core.code.IndexStatus;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.process.RunningProcess;
import dev.joao.skeptic.index.IndexModule;
import dev.joao.skeptic.index.IndexReport;
import dev.joao.skeptic.index.IndexStore;
import dev.joao.skeptic.index.SqliteCodeFacts;
import dev.joao.skeptic.store.SchemaMigrator;
import dev.joao.skeptic.store.SqliteDataSources;
import dev.joao.skeptic.workflows.index.IndexLauncher;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The child JVM's main as the app ships it, and the nightly schedule and cache defaults. */
class IndexWiringMainTest {
    private static final ZoneId LISBON = ZoneId.of("Europe/Lisbon");

    @TempDir
    Path temp;

    @Test
    void theAppsMainIndexesACommitInAChildJvm() throws Exception {
        Path source = temp.resolve("src");
        Files.createDirectories(source.resolve("io/x"));
        Files.writeString(source.resolve("io/x/Hello.java"), "package io.x; class Hello { void wave() {} }\n");
        Path db = temp.resolve("index.db");
        Path report = temp.resolve("report.json");
        CommitSha commit = CommitSha.of("d".repeat(40));
        List<String> command = List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx256m",
                "-cp",
                System.getProperty("java.class.path"),
                IndexWiring.IndexMain.class.getName(),
                "--commit",
                commit.hex(),
                "--source",
                source.toString(),
                "--work",
                temp.resolve("work").toString(),
                "--db",
                db.toString(),
                "--report",
                report.toString(),
                "--javac",
                Path.of(System.getProperty("java.home"), "bin", "javac").toString(),
                "--release",
                "21",
                "--generation-timeout-ms",
                "60000");

        // stdin stays open while it runs, as the handler keeps it: the child halts when it closes
        RunningProcess child = ProcessRunners.jdk()
                .start(ProcessSpec.of(command)
                        .in(temp)
                        .openStdin()
                        .stdoutToFile(temp.resolve("index.log"))
                        .build());
        ByteArrayOutputStream stderr = new ByteArrayOutputStream();
        Thread drain = Thread.ofVirtual().start(() -> {
            try (InputStream in = child.stderr()) {
                in.transferTo(stderr);
            } catch (IOException e) {
                // The child is gone
            }
        });
        int status = child.waitFor();
        child.stdin().close();
        drain.join();

        assertThat(status).as(stderr.toString(StandardCharsets.UTF_8)).isEqualTo(IndexLauncher.OK);
        assertThat(report).isRegularFile();
        try (HikariDataSource index = SqliteDataSources.open(db)) {
            SchemaMigrator.migrate(index, List.of(IndexModule.SCHEMA));
            IndexReport stored = new IndexStore(index).report(commit).orElseThrow();
            assertThat(stored.state()).isEqualTo(IndexStatus.State.READY);
            assertThat(new SqliteCodeFacts(index).symbol(commit, SymbolId.of("io.x.Hello#wave()")))
                    .isPresent();
        }
    }

    @Test
    void theNightlyRunsAtTheNextOccurrenceOfItsTime() {
        assertThat(IndexWiring.untilNext(LocalTime.of(3, 0), at("2026-12-08T01:30:00")))
                .isEqualTo(Duration.ofMinutes(90));
        assertThat(IndexWiring.untilNext(LocalTime.of(3, 0), at("2026-12-08T03:00:00")))
                .isEqualTo(Duration.ofDays(1));
        assertThat(IndexWiring.untilNext(LocalTime.of(3, 0), at("2026-12-08T22:00:00")))
                .isEqualTo(Duration.ofHours(5));
    }

    @Test
    void aConfiguredBazelCacheWinsAndOtherwiseBazelsDefaultIsUsedOnlyIfItExists() {
        assertThat(IndexWiring.bazelCache(temp.resolve("cache/../cache").toString(), "nobody"))
                .contains(temp.resolve("cache"));
        assertThat(IndexWiring.bazelCache(null, "skeptic-no-such-user")).isEmpty();
        assertThat(IndexWiring.bazelCache(" ", "skeptic-no-such-user")).isEmpty();
    }

    private static Clock at(String local) {
        Instant instant = java.time.LocalDateTime.parse(local).atZone(LISBON).toInstant();
        return Clock.fixed(instant, LISBON);
    }
}
