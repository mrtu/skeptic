package dev.joao.skeptic.workflows.index;

import dev.joao.skeptic.index.IndexerConfig;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.regex.Pattern;

/**
 * How the {@code index} job runs.
 *
 * @param runBaseDir the run root: each job exports its commit into {@code <runBaseDir>/<job id>} and deletes it after
 * @param indexer the indexer's settings. Its {@code workRoot} is replaced by one inside the job's directory
 * @param execution in the app's JVM or in a child JVM
 * @param logDir where a failed run's child log is kept, as {@code <job id>.log}, the newest {@link #LOGS_KEPT} only
 *     (wave M3b review, N20-6). The app passes a directory under its data directory
 */
public record IndexSettings(Path runBaseDir, IndexerConfig indexer, Execution execution, Path logDir) {

    /** How many failed runs' logs are kept, the newest. */
    public static final int LOGS_KEPT = 10;

    /** The most bytes of a child's stdout written to its log, so a runaway child can't fill the disk. */
    public static final long LOG_BYTES = 4L * 1024 * 1024;

    /** With the logs kept in {@code index-logs} under the run root. */
    public IndexSettings(Path runBaseDir, IndexerConfig indexer, Execution execution) {
        this(runBaseDir, indexer, execution, runBaseDir.resolve("index-logs"));
    }

    /** Where the indexer runs. */
    public sealed interface Execution permits InProcess, ChildJvm {}

    /**
     * In the calling JVM. The bind's heap (about 2 GB on netspring, S1) then counts against the app's own, and a run
     * can't be stopped before it ends. For tests and small trees.
     */
    public record InProcess() implements Execution {}

    /**
     * In a child JVM started through {@code ProcessRunner}, the app's choice: the bind's heap is capped and returned
     * to the system when the child exits, an out-of-memory error ends only the child, and a cancel or a shutdown
     * stops the run at once by terminating the child. The child stops by itself when its parent dies (its stdin
     * closes).
     *
     * @param java the {@code java} executable
     * @param classpath the child's classpath: the app's, unpacked when the app runs from a boot jar
     * @param mainClass a main that calls {@link IndexLauncher#run} (the app's {@code IndexWiring.IndexMain})
     * @param indexDb the {@code index.db} file the child writes, the one the app reads
     * @param maxHeap the child's {@code -Xmx}, such as {@code 4g} (DESIGN §9.2: under 4 GB)
     * @param timeout how long a run may take before the child is terminated and the job fails
     * @param jvmOptions further JVM options, before the main class
     */
    public record ChildJvm(
            Path java,
            String classpath,
            String mainClass,
            Path indexDb,
            String maxHeap,
            Duration timeout,
            List<String> jvmOptions)
            implements Execution {

        private static final Pattern HEAP = Pattern.compile("[1-9][0-9]*[kKmMgG]?");

        public ChildJvm {
            jvmOptions = List.copyOf(jvmOptions);
            if (!HEAP.matcher(maxHeap).matches()) {
                throw new IllegalArgumentException("maxHeap must be a size such as 4g: " + maxHeap);
            }
            if (timeout.isNegative() || timeout.isZero()) {
                throw new IllegalArgumentException("timeout must be positive: " + timeout);
            }
        }

        /** The default heap cap: DESIGN §9.2 allows 4 GB, S1 measured 1.9 to 2.2 GB on netspring. */
        public static final String DEFAULT_MAX_HEAP = "4g";

        /** The default run limit: DESIGN §9.2 allows 3 minutes, S1 took 20 to 30 seconds. */
        public static final Duration DEFAULT_TIMEOUT = Duration.ofMinutes(15);
    }

    /** The indexer's settings with its work root inside {@code jobDir}. */
    IndexerConfig indexerIn(Path jobDir) {
        return new IndexerConfig(
                jobDir.resolve("work"),
                indexer.bazelCache(),
                indexer.immutables(),
                indexer.javac(),
                indexer.javaRelease(),
                indexer.generationTimeout());
    }
}
