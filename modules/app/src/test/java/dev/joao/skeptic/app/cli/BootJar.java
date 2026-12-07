package dev.joao.skeptic.app.cli;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;
import org.jspecify.annotations.Nullable;

/**
 * Boot jars for the {@code ops/} tests, laid out as Spring Boot's {@code bootJar} lays them out
 * ({@code BOOT-INF/classes}, {@code BOOT-INF/lib/*.jar}), without running Gradle. {@link #full()} holds the app's
 * classes and every jar of this test's classpath, so {@code dev.joao.skeptic.app.RecorderMain} can start from it
 * once it is unpacked. Built once per test JVM.
 */
final class BootJar {

    private static final String APP_CLASSES = "/modules/app/build/classes/java/main";
    private static final String APP_RESOURCES = "/modules/app/build/resources/main";
    private static final Pattern APP_JAR = Pattern.compile(".*/modules/app/build/libs/app-[^/]*-plain\\.jar");

    private static @Nullable Path full;

    private BootJar() {}

    static synchronized Path full() {
        Path jar = full;
        if (jar == null) {
            jar = build();
            full = jar;
        }
        return jar;
    }

    /** A jar with the recorder class and nothing it needs: unpacked, the class fails to start. */
    static Path recorderOnly() {
        Path jar = Shell.tempDir("skeptic-bootjar").resolve("broken.jar");
        String recorder = "dev/joao/skeptic/app/RecorderMain.class";
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            Map<String, byte[]> classes = appClasses();
            put(zip, "BOOT-INF/classes/" + recorder, java.util.Objects.requireNonNull(classes.get(recorder)));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return jar;
    }

    /** Any zip that isn't a Skeptic boot jar. */
    static Path notABootJar() {
        Path jar = Shell.tempDir("skeptic-bootjar").resolve("other.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            zip.putNextEntry(new ZipEntry("META-INF/MANIFEST.MF"));
            zip.write("Manifest-Version: 1.0\n".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return jar;
    }

    private static Path build() {
        Path jar = Shell.tempDir("skeptic-bootjar").resolve("app-test.jar");
        try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(jar))) {
            zip.setLevel(Deflater.NO_COMPRESSION);
            put(
                    zip,
                    "META-INF/MANIFEST.MF",
                    "Manifest-Version: 1.0\nStart-Class: dev.joao.skeptic.app.SkepticApplication\n"
                            .getBytes(StandardCharsets.UTF_8));
            Map<String, byte[]> classes = appClasses();
            if (!classes.containsKey("dev/joao/skeptic/app/RecorderMain.class")) {
                throw new IllegalStateException("the app's classes are not on the test classpath: " + classpath());
            }
            for (Map.Entry<String, byte[]> entry : classes.entrySet()) {
                put(zip, "BOOT-INF/classes/" + entry.getKey(), entry.getValue());
            }
            int n = 0;
            for (String entry : classpath()) {
                Path path = Path.of(entry);
                if (Files.isRegularFile(path) && entry.endsWith(".jar") && !isApp(entry)) {
                    zip.putNextEntry(new ZipEntry("BOOT-INF/lib/" + n++ + "-" + path.getFileName()));
                    Files.copy(path, zip);
                    zip.closeEntry();
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return jar;
    }

    /**
     * The app's own classes and resources, by path inside {@code BOOT-INF/classes}: from its main output
     * directories, or from its plain jar when Gradle puts that on the test classpath instead.
     */
    private static Map<String, byte[]> appClasses() throws IOException {
        Map<String, byte[]> classes = new TreeMap<>();
        for (String entry : classpath()) {
            Path path = Path.of(entry);
            String unix = entry.replace(File.separatorChar, '/');
            if (Files.isDirectory(path) && (unix.endsWith(APP_CLASSES) || unix.endsWith(APP_RESOURCES))) {
                try (Stream<Path> files = Files.walk(path)) {
                    for (Path file : files.filter(Files::isRegularFile).toList()) {
                        classes.putIfAbsent(
                                path.relativize(file).toString().replace(File.separatorChar, '/'),
                                Files.readAllBytes(file));
                    }
                }
            } else if (Files.isRegularFile(path) && APP_JAR.matcher(unix).matches()) {
                try (ZipFile zip = new ZipFile(path.toFile())) {
                    for (ZipEntry e : java.util.Collections.list(zip.entries())) {
                        if (!e.isDirectory() && !e.getName().startsWith("META-INF/")) {
                            try (var in = zip.getInputStream(e)) {
                                classes.putIfAbsent(e.getName(), in.readAllBytes());
                            }
                        }
                    }
                }
            }
        }
        return classes;
    }

    /** The app's own jars: its plain jar is unpacked into classes, its test fixtures stay out. */
    private static boolean isApp(String entry) {
        return entry.replace(File.separatorChar, '/').matches(".*/modules/app/build/libs/app-[^/]*\\.jar");
    }

    private static List<String> classpath() {
        return List.of(System.getProperty("java.class.path").split(File.pathSeparator));
    }

    private static void put(ZipOutputStream zip, String name, byte[] bytes) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(bytes);
        zip.closeEntry();
    }
}
