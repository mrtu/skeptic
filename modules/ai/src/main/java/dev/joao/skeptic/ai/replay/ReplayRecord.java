package dev.joao.skeptic.ai.replay;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/**
 * A replay record: one line in a JSONL file recording a gh or linear CLI call.
 *
 * @param v format version (always 1)
 * @param cli "gh" or "linear"
 * @param key lookup key: {@code sha256_hex(cli + "\0" + argv[0] + "\0" + ... + "\0" + stdin_sha256_or_empty)}
 * @param argv arguments after the executable name, exactly as received
 * @param cwdRelative working directory relative to the per-job clone root (for diagnosis, not part of key)
 * @param stdin stdin body if the call read stdin, otherwise null
 * @param exit exit status of the real CLI
 * @param stdout stdout body
 * @param stderr stderr body
 * @param recordedAt when the call was recorded
 * @param durationMs how long the call took in milliseconds
 * @param dupIndex for duplicate keys: 0-based index of this record among all with the same key (assigned at sync)
 * @param refused true if the recorder refused this call (did not execute it)
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ReplayRecord(
        @JsonProperty("v") int v,
        @JsonProperty("cli") String cli,
        @JsonProperty("key") String key,
        @JsonProperty("argv") List<String> argv,
        @JsonProperty("cwdRelative") String cwdRelative,
        @Nullable @JsonProperty("stdin") RecordBody stdin,
        @JsonProperty("exit") int exit,
        @JsonProperty("stdout") RecordBody stdout,
        @JsonProperty("stderr") RecordBody stderr,
        @JsonProperty("recordedAt") Instant recordedAt,
        @JsonProperty("durationMs") long durationMs,
        @Nullable @JsonProperty("dupIndex") Integer dupIndex,
        @Nullable @JsonProperty("refused") Boolean refused) {

    @JsonCreator
    public ReplayRecord {
        argv = List.copyOf(argv);
    }

    /** Returns true if this record was refused by the allow list. */
    public boolean isRefused() {
        return refused != null && refused;
    }

    /** Returns the dupIndex if present, otherwise empty. */
    public Optional<Integer> getDupIndex() {
        return Optional.ofNullable(dupIndex);
    }

    /** Returns a copy with the given duplicate index. */
    public ReplayRecord withDupIndex(int index) {
        return new ReplayRecord(
                v, cli, key, argv, cwdRelative, stdin, exit, stdout, stderr, recordedAt, durationMs, index, refused);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private int v = 1;
        private @Nullable String cli;
        private @Nullable String key;
        private @Nullable List<String> argv;
        private String cwdRelative = ".";
        private @Nullable RecordBody stdin = null;
        private int exit;
        private @Nullable RecordBody stdout;
        private @Nullable RecordBody stderr;
        private @Nullable Instant recordedAt;
        private long durationMs;
        private @Nullable Integer dupIndex = null;
        private @Nullable Boolean refused = null;

        public Builder cli(String cli) {
            this.cli = cli;
            return this;
        }

        public Builder key(String key) {
            this.key = key;
            return this;
        }

        public Builder argv(List<String> argv) {
            this.argv = argv;
            return this;
        }

        public Builder cwdRelative(String cwdRelative) {
            this.cwdRelative = cwdRelative;
            return this;
        }

        public Builder stdin(@Nullable RecordBody stdin) {
            this.stdin = stdin;
            return this;
        }

        public Builder exit(int exit) {
            this.exit = exit;
            return this;
        }

        public Builder stdout(RecordBody stdout) {
            this.stdout = stdout;
            return this;
        }

        public Builder stderr(RecordBody stderr) {
            this.stderr = stderr;
            return this;
        }

        public Builder recordedAt(Instant recordedAt) {
            this.recordedAt = recordedAt;
            return this;
        }

        public Builder durationMs(long durationMs) {
            this.durationMs = durationMs;
            return this;
        }

        public Builder dupIndex(@Nullable Integer dupIndex) {
            this.dupIndex = dupIndex;
            return this;
        }

        public Builder refused(boolean refused) {
            this.refused = refused ? true : null;
            return this;
        }

        public ReplayRecord build() {
            java.util.Objects.requireNonNull(cli, "cli is required");
            java.util.Objects.requireNonNull(key, "key is required");
            java.util.Objects.requireNonNull(argv, "argv is required");
            java.util.Objects.requireNonNull(stdout, "stdout is required");
            java.util.Objects.requireNonNull(stderr, "stderr is required");
            java.util.Objects.requireNonNull(recordedAt, "recordedAt is required");

            return new ReplayRecord(
                    v,
                    cli,
                    key,
                    argv,
                    cwdRelative,
                    stdin,
                    exit,
                    stdout,
                    stderr,
                    recordedAt,
                    durationMs,
                    dupIndex,
                    refused);
        }
    }
}
