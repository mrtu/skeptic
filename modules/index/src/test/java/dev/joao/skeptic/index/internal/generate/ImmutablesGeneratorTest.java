package dev.joao.skeptic.index.internal.generate;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.process.ProcessResult;
import dev.joao.skeptic.core.process.ProcessSpec;
import dev.joao.skeptic.core.testing.ScriptedProcessRunner;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ImmutablesGeneratorTest {

    private static final Path JAVAC = Path.of("/jdk/bin/javac");

    @TempDir
    Path temp;

    private Path source(String name, String text) throws IOException {
        Path file = temp.resolve("src").resolve(name);
        Files.createDirectories(file.getParent());
        Files.writeString(file, text);
        return file;
    }

    private ImmutablesGenerator.Request request(List<Path> sources) throws IOException {
        return new ImmutablesGenerator.Request(
                sources,
                List.of(Path.of("/cp/a.jar"), Path.of("/cp/b c.jar")),
                Path.of("/cache/org.immutables_value-2.10.1.jar"),
                Files.createDirectories(temp.resolve("work")),
                JAVAC,
                "21",
                Duration.ofMinutes(1));
    }

    /** The arguments javac was given in its @argfile, unquoted. */
    private static List<String> arguments(ProcessSpec spec) {
        try {
            Path argfile = Path.of(spec.command().get(1).substring(1));
            return Files.readAllLines(argfile).stream()
                    .map(l ->
                            l.substring(1, l.length() - 1).replace("\\\"", "\"").replace("\\\\", "\\"))
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Plays javac -proc:only: writes one generated file under -s and exits 1, as javac does on netspring. */
    private static ProcessResult generateOne(ProcessSpec spec) {
        List<String> args = arguments(spec);
        Path out = Path.of(args.get(args.indexOf("-s") + 1)).resolve("a/m/BloqT.java");
        try {
            Files.createDirectories(out.getParent());
            Files.writeString(out, "package a.m; final class BloqT {}");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return ProcessResult.failed(1, "error: cannot find symbol");
    }

    @Test
    void runsJavacProcOnlyOverTheInputSetAndJudgesSuccessByGeneratedFiles() throws IOException {
        Path seed = source("m/Bloq.java", "package a.m;\n@Value.Immutable interface Bloq {}");
        source("m/Other.java", "package a.m;\nclass Other {}");
        ScriptedProcessRunner javac = new ScriptedProcessRunner()
                .on(ScriptedProcessRunner.cmd(JAVAC.toString()), ImmutablesGeneratorTest::generateOne);

        ImmutablesGenerator.Result result = new ImmutablesGenerator(javac).generate(request(List.of(seed)));

        assertThat(result.generated()).isEqualTo(1);
        assertThat(result.inputs()).isEqualTo(1);
        assertThat(result.sourceDir()).contains(temp.resolve("work/gen"));
        assertThat(result.detail()).contains("cannot find symbol");
        ProcessSpec call = javac.calls().getFirst();
        assertThat(call.command()).hasSize(2);
        assertThat(call.command().get(1)).startsWith("@");
        assertThat(arguments(call))
                .containsExactly(
                        "-proc:only",
                        "-processorpath",
                        "/cache/org.immutables_value-2.10.1.jar",
                        "-cp",
                        "/cp/a.jar:/cp/b c.jar",
                        "--release",
                        "21",
                        "-nowarn",
                        "-s",
                        temp.resolve("work/gen").toString(),
                        "-d",
                        temp.resolve("work/classes").toString(),
                        seed.toString());
    }

    @Test
    void compilesStyleAnnotationsFirstAndAddsThemToTheClasspath() throws IOException {
        Path style = source("m/MyStyle.java", "package a.m;\n@Value.Style public @interface MyStyle {}");
        ScriptedProcessRunner javac = new ScriptedProcessRunner()
                .on(spec -> arguments(spec).contains("-proc:none"), ProcessResult.ok(""))
                .on(ScriptedProcessRunner.cmd(JAVAC.toString()), ImmutablesGeneratorTest::generateOne);

        new ImmutablesGenerator(javac).generate(request(List.of(style)));

        assertThat(javac.calls()).hasSize(2);
        List<String> styleArgs = arguments(javac.calls().get(0));
        assertThat(styleArgs).contains("-proc:none", style.toString());
        assertThat(styleArgs.get(styleArgs.indexOf("-d") + 1))
                .isEqualTo(temp.resolve("work/style-classes").toString());
        List<String> generateArgs = arguments(javac.calls().get(1));
        assertThat(generateArgs.get(generateArgs.indexOf("-cp") + 1))
                .startsWith(temp.resolve("work/style-classes") + ":");
    }

    @Test
    void reportsNothingGeneratedWithJavacOutput() throws IOException {
        Path seed = source("m/Bloq.java", "package a.m;\n@Value.Immutable interface Bloq {}");
        ScriptedProcessRunner javac = new ScriptedProcessRunner()
                .on(ScriptedProcessRunner.cmd(JAVAC.toString()), ProcessResult.failed(2, "error: invalid flag"));

        ImmutablesGenerator.Result result = new ImmutablesGenerator(javac).generate(request(List.of(seed)));

        assertThat(result.sourceDir()).isEmpty();
        assertThat(result.generated()).isZero();
        assertThat(result.detail()).isEqualTo("error: invalid flag");
    }

    @Test
    void skipsJavacWithoutImmutablesTypes() throws IOException {
        Path plain = source("m/Plain.java", "package a.m;\nclass Plain {}");
        ScriptedProcessRunner javac = new ScriptedProcessRunner();
        ImmutablesGenerator.Result result = new ImmutablesGenerator(javac).generate(request(List.of(plain)));
        assertThat(result.sourceDir()).isEmpty();
        assertThat(result.detail()).isEqualTo("no Immutables types");
        assertThat(javac.calls()).isEmpty();
    }

    @Test
    void quotesArgfileArguments() {
        assertThat(ImmutablesGenerator.quote("/a b/c\"d\\e")).isEqualTo("\"/a b/c\\\"d\\\\e\"");
    }
}
