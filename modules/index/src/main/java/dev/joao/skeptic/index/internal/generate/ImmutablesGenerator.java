package dev.joao.skeptic.index.internal.generate;

import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessRunner;
import dev.joao.skeptic.core.process.ProcessSpec;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * Generates the Immutables sources of one commit with {@code javac -proc:only} (DESIGN §9.2, S1), so the bind sees
 * types such as {@code BloqT} that only exist after annotation processing.
 *
 * <ol>
 *   <li>Annotation types that carry {@code @Value.Style} (such as {@code @PolymonImmutableStyle}) are compiled first,
 *       because the processor reads them as classes.
 *   <li>The processor then runs over {@link GenerationInputs}, not every file: with every file javac stops at the
 *       first unresolved member reference and never processes.
 *   <li>javac exits 1 here even when generation worked, because of unresolved symbols elsewhere. Success is judged by
 *       the generated files.
 * </ol>
 */
public final class ImmutablesGenerator {

    private static final int DETAIL_CHARS = 4000;

    private final ProcessRunner runner;

    public ImmutablesGenerator(ProcessRunner runner) {
        this.runner = runner;
    }

    /**
     * What to generate from.
     *
     * @param sources every source file of the commit
     * @param classpath the bind classpath
     * @param processorJar the pinned processor jar, already verified
     * @param workDir an empty directory for javac's inputs and outputs
     * @param javac the javac executable
     * @param release the {@code --release} level
     */
    public record Request(
            List<Path> sources,
            List<Path> classpath,
            Path processorJar,
            Path workDir,
            Path javac,
            String release,
            Duration timeout) {
        public Request {
            sources = List.copyOf(sources);
            classpath = List.copyOf(classpath);
        }
    }

    /**
     * What generation produced.
     *
     * @param sourceDir the generated sources, present when at least one file was generated
     * @param inputs files passed to the processor
     * @param generated files generated
     * @param detail why nothing was generated, or javac's first lines of output
     */
    public record Result(Optional<Path> sourceDir, int inputs, int generated, String detail) {}

    public Result generate(Request request) {
        GenerationInputs inputs = GenerationInputs.of(request.sources());
        if (inputs.seeds() == 0) {
            return new Result(Optional.empty(), 0, 0, "no Immutables types");
        }
        try {
            Path gen = Files.createDirectories(request.workDir().resolve("gen"));
            Path classes = Files.createDirectories(request.workDir().resolve("classes"));
            List<Path> classpath = new ArrayList<>(request.classpath());
            compileStyles(request, inputs.styles(), classpath);

            List<String> arguments = new ArrayList<>(List.of(
                    "-proc:only",
                    "-processorpath",
                    request.processorJar().toString(),
                    "-cp",
                    joined(classpath),
                    "--release",
                    request.release(),
                    "-nowarn",
                    "-s",
                    gen.toString(),
                    "-d",
                    classes.toString()));
            inputs.files().forEach(f -> arguments.add(f.toString()));
            ProcessResult result = javac(request, arguments, "generate-args.txt");
            int generated = countJava(gen);
            String detail = firstChars(result.stderrText() + result.stdoutText());
            return new Result(
                    generated > 0 ? Optional.of(gen) : Optional.empty(),
                    inputs.files().size(),
                    generated,
                    result.timedOut() ? "javac timed out. " + detail : detail);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void compileStyles(Request request, List<Path> styles, List<Path> classpath) throws IOException {
        if (styles.isEmpty()) {
            return;
        }
        Path styleClasses = Files.createDirectories(request.workDir().resolve("style-classes"));
        List<String> arguments = new ArrayList<>(List.of(
                "-proc:none",
                "-cp",
                joined(classpath),
                "--release",
                request.release(),
                "-nowarn",
                "-d",
                styleClasses.toString()));
        styles.forEach(s -> arguments.add(s.toString()));
        ProcessResult result = javac(request, arguments, "style-args.txt");
        if (result.succeeded()) {
            classpath.addFirst(styleClasses);
        }
    }

    /** Runs javac with its arguments in an @argfile, since the classpath and file list exceed comfortable argv. */
    private ProcessResult javac(Request request, List<String> arguments, String argfileName) throws IOException {
        Path argfile = request.workDir().resolve(argfileName);
        List<String> lines = arguments.stream().map(ImmutablesGenerator::quote).toList();
        Files.write(argfile, lines, StandardCharsets.UTF_8);
        return runner.run(ProcessSpec.of(request.javac().toString(), "@" + argfile)
                .in(request.workDir())
                .timeout(request.timeout())
                .build());
    }

    /** One javac argfile argument, quoted so spaces and quotes in paths survive. */
    static String quote(String argument) {
        return '"' + argument.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }

    private static String joined(List<Path> paths) {
        return String.join(
                File.pathSeparator, paths.stream().map(Path::toString).toList());
    }

    private static int countJava(Path dir) throws IOException {
        try (Stream<Path> files = Files.walk(dir)) {
            return (int) files.filter(f -> f.toString().endsWith(".java")).count();
        }
    }

    private static String firstChars(String text) {
        return text.length() <= DETAIL_CHARS ? text : text.substring(0, DETAIL_CHARS);
    }
}
