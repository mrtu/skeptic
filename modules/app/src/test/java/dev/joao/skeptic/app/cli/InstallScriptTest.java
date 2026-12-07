package dev.joao.skeptic.app.cli;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.app.cli.Shell.Result;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * {@code ops/install.sh} and {@code ops/uninstall.sh} in a {@link FakeMac}: the dry run changes and runs nothing,
 * the install lays out {@code ~/.skeptic/app}, writes a plist that runs the jar with the recorder classpath, loads
 * it, and can be run again; uninstall keeps the data.
 */
class InstallScriptTest {

    final FakeMac mac = new FakeMac();

    @Test
    void theDryRunPrintsEveryStepAndChangesNothing() throws IOException {
        Files.createDirectories(mac.skeptic());
        Files.writeString(mac.skeptic().resolve("config"), "port=7781\n");
        Map<String, String> before = tree(mac.root);

        Result result = mac.install("--dry-run");

        assertThat(result.exit()).as("%s", result).isZero();
        assertThat(result.out().lines().filter(l -> l.startsWith("would ")))
                .extracting(l -> l.split(":| \\(|,| into| to ")[0])
                .containsExactly(
                        "would build the boot jar",
                        "would create " + mac.skeptic(),
                        "would unpack the jar",
                        "would stop the running agent",
                        "would move " + mac.skeptic().resolve("app.new"),
                        "would write port=7781",
                        "would write " + mac.plist(),
                        "would load the agent",
                        "would wait up");
        assertThat(result.out())
                .contains("(recorder classpath " + mac.skeptic() + "/app/recorder/BOOT-INF/classes:" + mac.skeptic()
                        + "/app/recorder/BOOT-INF/lib/*, PATH ")
                .contains("would load the agent: launchctl bootstrap gui/" + FakeMac.uid() + " " + mac.plist())
                .contains("if loaded, waiting up to 60 s for it to exit")
                .endsWith("Dry run: nothing was changed\n");
        assertThat(tree(mac.root)).as("files under the fake home").isEqualTo(before);
        assertThat(mac.launchctlCalls()).as("launchctl calls").isEmpty();
        assertThat(mac.gradlewCalls()).as("gradlew calls").isEmpty();
    }

    @Test
    void theDryRunWithAJarChecksItButChangesNothing() {
        Map<String, String> before = tree(mac.root);

        Result result = mac.install("--dry-run", "--jar", BootJar.full().toString());

        assertThat(result.exit()).as("%s", result).isZero();
        assertThat(result.out()).contains("using " + BootJar.full()).doesNotContain("would build");
        assertThat(tree(mac.root)).isEqualTo(before);
        assertThat(mac.launchctlCalls()).isEmpty();
    }

    @Test
    void theInstallLaysOutTheAppAndLoadsTheAgent() throws Exception {
        Result result = mac.install("--jar", BootJar.full().toString(), "--no-wait");

        assertThat(result.exit()).as("%s", result).isZero();
        Path app = mac.skeptic().resolve("app");
        assertThat(sha256(app.resolve("skeptic.jar"))).isEqualTo(sha256(BootJar.full()));
        assertThat(app.resolve("recorder/BOOT-INF/classes/dev/joao/skeptic/app/RecorderMain.class"))
                .isRegularFile();
        assertThat(app.resolve("recorder/BOOT-INF/lib")).isDirectoryContaining("glob:**.jar");
        assertThat(mac.skeptic().resolve("app.new")).doesNotExist();
        assertThat(mac.skeptic().resolve("app.old")).doesNotExist();
        assertThat(mac.skeptic().resolve("logs")).isDirectory();
        assertThat(mac.skeptic().resolve("config")).content().contains("\nport=7779\n");
        assertThat(mac.launchctlCalls())
                .containsExactly(
                        "launchctl print gui/UID/dev.joao.skeptic", "launchctl bootstrap gui/UID " + mac.plist());
        assertThat(mac.gradlewCalls()).isEmpty();

        Map<String, Node> plist = plist(mac.plist());
        String home = mac.skeptic().toString();
        assertThat(text(plist.get("Label"))).isEqualTo("dev.joao.skeptic");
        assertThat(strings(plist.get("ProgramArguments")))
                .containsExactly(
                        System.getProperty("java.home") + "/bin/java",
                        "--enable-native-access=ALL-UNNAMED",
                        "-jar",
                        home + "/app/skeptic.jar",
                        "--server.port=7779",
                        "--skeptic.sync.recorder-classpath=" + home + "/app/recorder/BOOT-INF/classes:" + home
                                + "/app/recorder/BOOT-INF/lib/*",
                        "--skeptic.review.preflight-at-start-up=true",
                        "--logging.file.name=" + home + "/logs/skeptic.log");
        assertThat(text(plist.get("WorkingDirectory"))).isEqualTo(home);
        assertThat(plist.get("RunAtLoad").getNodeName()).isEqualTo("true");
        assertThat(plist.get("KeepAlive").getNodeName()).isEqualTo("true");
        // F5-3: launchd's SIGKILL comes after the app has stopped claude and given jobs their grace
        assertThat(plist.get("ExitTimeOut").getNodeName()).isEqualTo("integer");
        assertThat(Integer.parseInt(plist.get("ExitTimeOut").getTextContent())).isBetween(40, 50);
        assertThat(text(plist.get("StandardErrorPath"))).isEqualTo(home + "/logs/stderr.log");
        Map<String, Node> env = dict(plist.get("EnvironmentVariables"));
        assertThat(text(env.get("PATH")).split(":")).contains("/usr/bin", "/bin");
        assertThat(FakeMac.read(mac.plist())).doesNotContainPattern("@[A-Z_]+@");
    }

    /**
     * FIX-6 C1 and C3: the installed app registers the review handler from its own files, with the working directory
     * launchd gives it ({@code ~/.skeptic}, where there is no {@code contracts/}), and runs the pre-flight canary at
     * start-up with the {@code claude} the install found. The boot jar of these tests has no Spring Boot loader, so
     * the app starts from the installed, unpacked copy of the jar (the recorder classpath) with the plist's own
     * arguments, working directory and {@code PATH}.
     */
    @Test
    void theInstalledAppRegistersTheReviewHandlerAndRunsThePreflightFromItsOwnFiles() throws Exception {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        Result installed =
                mac.install("--jar", BootJar.full().toString(), "--no-wait", "--port", Integer.toString(port));
        assertThat(installed.exit()).as("%s", installed).isZero();
        // The canary's run directory copies the user's skill, as a review's does
        Path skill = mac.home.resolve(".claude-optz/skills/code-review");
        Files.createDirectories(skill.resolve("scripts"));
        for (String file : List.of("SKILL.md", "scripts/review_lint.py")) {
            Files.copy(Shell.REPO.resolve("fixtures/workflows/skill").resolve(file), skill.resolve(file));
        }

        Map<String, Node> plist = plist(mac.plist());
        List<String> args = strings(plist.get("ProgramArguments"));
        Path workingDirectory = Path.of(text(plist.get("WorkingDirectory")));
        String path = text(dict(plist.get("EnvironmentVariables")).get("PATH"));
        String recorderClasspath = args.stream()
                .filter(a -> a.startsWith("--skeptic.sync.recorder-classpath="))
                .findFirst()
                .orElseThrow()
                .substring("--skeptic.sync.recorder-classpath=".length());
        int jar = args.indexOf("-jar");
        List<String> command = new ArrayList<>(args.subList(0, jar));
        command.add("-Duser.home=" + mac.home);
        command.add("-cp");
        command.add(recorderClasspath);
        command.add("dev.joao.skeptic.app.SkepticApplication");
        command.addAll(args.subList(jar + 2, args.size()));
        command.add("--logging.pattern.console=");
        assertThat(workingDirectory).isEqualTo(mac.skeptic());
        assertThat(workingDirectory.resolve("contracts")).doesNotExist();

        dev.joao.skeptic.core.process.RunningProcess app = dev.joao.skeptic.cli.ProcessRunners.jdk()
                .start(dev.joao.skeptic.core.process.ProcessSpec.of(command)
                        .in(workingDirectory)
                        .env(Map.of("PATH", path, "HOME", mac.home.toString(), "LANG", "en_US.UTF-8"))
                        .cleanEnvironment()
                        .stdoutToFile(mac.root.resolve("app-stdout.log"))
                        .timeout(java.time.Duration.ofMinutes(5))
                        .build());
        try {
            Path log = mac.skeptic().resolve("logs/skeptic.log");
            Path ledger = mac.skeptic().resolve("preflight.jsonl");
            awaitInstalled(
                    "the review handler's registration",
                    app,
                    () -> read(log).contains("REVIEW jobs registered")
                            || read(log).contains("REVIEW jobs are refused"));
            assertThat(read(log))
                    .contains("REVIEW jobs registered: claude " + mac.root.resolve("bin/claude")
                            + ", settings schema classpath:/ai/rundir/claude-settings.schema.json");
            awaitInstalled(
                    "the start-up canary's result", app, () -> !read(ledger).isBlank());
            assertThat(read(ledger)).contains("\"cliVersion\":\"2.1.322\"");
            assertThat(read(log)).contains("Running the pre-flight canary at start-up");
        } finally {
            app.terminate(java.time.Duration.ofSeconds(10));
        }
    }

    private static String read(Path file) {
        return Files.exists(file) ? FakeMac.read(file) : "";
    }

    private static void awaitInstalled(
            String what, dev.joao.skeptic.core.process.RunningProcess app, java.util.function.BooleanSupplier done)
            throws InterruptedException {
        long deadline = System.nanoTime() + java.time.Duration.ofMinutes(3).toNanos();
        while (!done.getAsBoolean()) {
            assertThat(app.isAlive())
                    .as("the installed app is running while waiting for " + what)
                    .isTrue();
            assertThat(System.nanoTime()).as("waiting for " + what).isLessThan(deadline);
            Thread.sleep(100);
        }
    }

    @Test
    void theSkepticDirectoryIsOwnerOnlyEvenWhenItExisted() throws Exception {
        Files.createDirectories(mac.skeptic());
        Files.setPosixFilePermissions(mac.skeptic(), PosixFilePermissions.fromString("rwxr-xr-x"));

        Result result = mac.install("--jar", BootJar.full().toString(), "--no-wait");

        assertThat(result.exit()).as("%s", result).isZero();
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(mac.skeptic())))
                .isEqualTo("rwx------");
    }

    @Test
    void aReinstallWaitsForTheOldAgentToExitBeforeLoadingTheNewOne() throws Exception {
        assertThat(mac.install("--jar", BootJar.full().toString(), "--no-wait").exit())
                .isZero();

        Result again = mac.shell
                .env("FAKE_LAUNCHCTL_EXIT_PRINTS", "4")
                .run(List.of(
                        Shell.REPO.resolve("ops/install.sh").toString(),
                        "--jar",
                        BootJar.full().toString(),
                        "--no-wait"));

        assertThat(again.exit()).as("%s", again).isZero();
        List<String> calls = mac.launchctlCalls();
        List<String> afterBootout =
                calls.subList(calls.lastIndexOf("launchctl bootout gui/UID/dev.joao.skeptic"), calls.size());
        // Four prints still see the exiting agent, the fifth doesn't, then one bootstrap
        assertThat(afterBootout)
                .containsExactly(
                        "launchctl bootout gui/UID/dev.joao.skeptic",
                        "launchctl print gui/UID/dev.joao.skeptic",
                        "launchctl print gui/UID/dev.joao.skeptic",
                        "launchctl print gui/UID/dev.joao.skeptic",
                        "launchctl print gui/UID/dev.joao.skeptic",
                        "launchctl print gui/UID/dev.joao.skeptic",
                        "launchctl bootstrap gui/UID " + mac.plist());
    }

    @Test
    void aFailedBootstrapIsRetriedAfterASlowExit() throws Exception {
        assertThat(mac.install("--jar", BootJar.full().toString(), "--no-wait").exit())
                .isZero();

        Result again = mac.shell
                .env("FAKE_LAUNCHCTL_EXIT_PRINTS", "1000000")
                .env("SKEPTIC_STOP_TIMEOUT", "1")
                .env("FAKE_LAUNCHCTL_BOOTSTRAP_FAILS", "2")
                .env("SKEPTIC_BOOTSTRAP_PAUSE", "0")
                .run(List.of(
                        Shell.REPO.resolve("ops/install.sh").toString(),
                        "--jar",
                        BootJar.full().toString(),
                        "--no-wait"));

        assertThat(again.exit()).as("%s", again).isZero();
        assertThat(again.err())
                .contains("the old agent is still loaded after 1 s")
                .contains("launchctl bootstrap failed (attempt 1 of 5)")
                .contains("launchctl bootstrap failed (attempt 2 of 5)");
        assertThat(mac.launchctlCalls())
                .filteredOn(c -> c.startsWith("launchctl bootstrap"))
                .hasSize(4);
    }

    @Test
    void aBootstrapThatKeepsFailingStopsWithTheFix() throws Exception {
        Result result = mac.shell
                .env("FAKE_LAUNCHCTL_BOOTSTRAP_FAILS", "100")
                .env("SKEPTIC_BOOTSTRAP_PAUSE", "0")
                .run(List.of(
                        Shell.REPO.resolve("ops/install.sh").toString(),
                        "--jar",
                        BootJar.full().toString(),
                        "--no-wait"));

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        assertThat(result.err())
                .contains("failed 5 times")
                .contains("The new app is installed but not running")
                .contains("launchctl bootout gui/" + FakeMac.uid() + "/dev.joao.skeptic")
                .contains("then run ops/install.sh again");
        assertThat(mac.launchctlCalls())
                .filteredOn(c -> c.startsWith("launchctl bootstrap"))
                .hasSize(5);
    }

    @Test
    void anUninstallWhoseUnloadFailsRemovesNothing() throws Exception {
        assertThat(mac.install("--jar", BootJar.full().toString(), "--no-wait").exit())
                .isZero();

        Result result = mac.shell
                .env("FAKE_LAUNCHCTL_BOOTOUT_FAILS", "1")
                .run(List.of(Shell.REPO.resolve("ops/uninstall.sh").toString()));

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        assertThat(result.err())
                .contains("bootout gui/" + FakeMac.uid() + "/dev.joao.skeptic failed")
                .contains("nothing was removed");
        assertThat(mac.plist()).exists();
        assertThat(mac.skeptic().resolve("app/skeptic.jar")).exists();
    }

    @Test
    void anUninstallWaitsForTheAgentToExitAndRemovesWhatAStoppedInstallLeft() throws Exception {
        assertThat(mac.install("--jar", BootJar.full().toString(), "--no-wait").exit())
                .isZero();
        Files.writeString(mac.skeptic().resolve("config.new"), "port=1\n");
        Files.createDirectories(mac.skeptic().resolve("app.new"));

        Result result = mac.shell
                .env("FAKE_LAUNCHCTL_EXIT_PRINTS", "3")
                .run(List.of(Shell.REPO.resolve("ops/uninstall.sh").toString()));

        assertThat(result.exit()).as("%s", result).isZero();
        assertThat(mac.launchctlCalls()
                        .subList(
                                mac.launchctlCalls().size() - 5,
                                mac.launchctlCalls().size()))
                .containsExactly(
                        "launchctl bootout gui/UID/dev.joao.skeptic",
                        "launchctl print gui/UID/dev.joao.skeptic",
                        "launchctl print gui/UID/dev.joao.skeptic",
                        "launchctl print gui/UID/dev.joao.skeptic",
                        "launchctl print gui/UID/dev.joao.skeptic");
        assertThat(mac.plist()).doesNotExist();
        assertThat(mac.skeptic().resolve("config.new")).doesNotExist();
        assertThat(mac.skeptic().resolve("app.new")).doesNotExist();
        assertThat(mac.skeptic().resolve("config")).exists();
    }

    @Test
    void installingAgainReplacesTheAppAndReloadsTheAgent() throws Exception {
        assertThat(mac.install("--jar", BootJar.full().toString(), "--no-wait").exit())
                .isZero();
        String firstPlist = FakeMac.read(mac.plist());
        Files.writeString(mac.skeptic().resolve("app/recorder/stale"), "from the first install");
        Files.writeString(mac.skeptic().resolve("skeptic.db"), "data");

        Result again = mac.install("--jar", BootJar.full().toString(), "--no-wait");

        assertThat(again.exit()).as("%s", again).isZero();
        assertThat(FakeMac.read(mac.plist())).isEqualTo(firstPlist);
        assertThat(mac.skeptic().resolve("app/recorder/stale")).doesNotExist();
        assertThat(mac.skeptic().resolve("skeptic.db")).hasContent("data");
        assertThat(mac.skeptic().resolve("config")).content().containsOnlyOnce("port=");
        assertThat(mac.launchctlCalls())
                .containsExactly(
                        "launchctl print gui/UID/dev.joao.skeptic",
                        "launchctl bootstrap gui/UID " + mac.plist(),
                        "launchctl print gui/UID/dev.joao.skeptic",
                        "launchctl bootout gui/UID/dev.joao.skeptic",
                        "launchctl print gui/UID/dev.joao.skeptic",
                        "launchctl bootstrap gui/UID " + mac.plist());
    }

    @Test
    void thePortFlagWinsAndOtherConfigIsKept() throws Exception {
        Files.createDirectories(mac.skeptic());
        Files.writeString(mac.skeptic().resolve("config"), "# mine\nhost=127.0.0.1\nport=7781\n");

        Result result = mac.install("--jar", BootJar.full().toString(), "--no-wait", "--port", "7790");

        assertThat(result.exit()).as("%s", result).isZero();
        assertThat(FakeMac.read(mac.skeptic().resolve("config"))).isEqualTo("# mine\nhost=127.0.0.1\nport=7790\n");
        assertThat(strings(plist(mac.plist()).get("ProgramArguments"))).contains("--server.port=7790");
    }

    @Test
    void thePortComesFromTheConfigWhenNotGiven() throws Exception {
        Files.createDirectories(mac.skeptic());
        Files.writeString(mac.skeptic().resolve("config"), "port = 7781\n");

        Result result = mac.install("--jar", BootJar.full().toString(), "--no-wait");

        assertThat(result.exit()).as("%s", result).isZero();
        assertThat(strings(plist(mac.plist()).get("ProgramArguments"))).contains("--server.port=7781");
    }

    @Test
    void theInstallWaitsUntilTheAgentRunsAndTheAppAnswers() throws IOException {
        try (StubSkeptic app = new StubSkeptic()) {
            Result result = mac.install("--jar", BootJar.full().toString(), "--port", Integer.toString(app.port()));

            assertThat(result.exit()).as("%s", result).isZero();
            assertThat(result.out())
                    .contains("Skeptic is running at http://127.0.0.1:" + app.port() + " (pid 4242, logs in "
                            + mac.skeptic().resolve("logs") + ")");
            assertThat(app.requests()).extracting(StubSkeptic.Request::uri).contains("/api/meta");
        }
    }

    @Test
    void theInstallFailsWhenTheAppNeverAnswers() throws IOException {
        int free;
        try (ServerSocket socket = new ServerSocket(0)) {
            free = socket.getLocalPort();
        }
        Result result = mac.shell
                .env("SKEPTIC_START_TIMEOUT", "2")
                .run(List.of(
                        Shell.REPO.resolve("ops/install.sh").toString(),
                        "--jar",
                        BootJar.full().toString(),
                        "--port",
                        Integer.toString(free)));

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        assertThat(result.err()).contains("Skeptic didn't answer on port " + free + " within 2 s");
    }

    @Test
    void aJarWhoseRecorderCannotStartIsRefusedBeforeTheRunningInstallIsTouched() throws Exception {
        assertThat(mac.install("--jar", BootJar.full().toString(), "--no-wait").exit())
                .isZero();
        String installed = sha256(mac.skeptic().resolve("app/skeptic.jar"));
        List<String> calls = mac.launchctlCalls();

        Result result = mac.install("--jar", BootJar.recorderOnly().toString(), "--no-wait");

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        assertThat(result.err()).contains("the recorder class doesn't start from the unpacked jar");
        assertThat(sha256(mac.skeptic().resolve("app/skeptic.jar"))).isEqualTo(installed);
        assertThat(mac.launchctlCalls()).as("no bootout").isEqualTo(calls);
    }

    @Test
    void somethingOtherThanABootJarIsRefused() {
        Result result = mac.install("--jar", BootJar.notABootJar().toString(), "--no-wait");

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        assertThat(result.err()).contains("is not a Skeptic boot jar");
        assertThat(mac.skeptic()).doesNotExist();
        assertThat(mac.launchctlCalls()).isEmpty();
    }

    @Test
    void javaOlderThan25IsRefused() throws IOException {
        Path oldJava = mac.root.resolve("old-jdk/bin/java");
        Files.createDirectories(oldJava.getParent());
        Files.writeString(oldJava, "#!/bin/sh\necho '    java.specification.version = 21' >&2\n");
        Files.setPosixFilePermissions(oldJava, PosixFilePermissions.fromString("rwxr-xr-x"));

        Result result = mac.shell
                .env("JAVA_HOME", mac.root.resolve("old-jdk").toString())
                .run(List.of(Shell.REPO.resolve("ops/install.sh").toString(), "--dry-run"));

        assertThat(result.exit()).as("%s", result).isEqualTo(1);
        assertThat(result.err()).contains("is Java 21, Skeptic needs 25 or later");
    }

    @Test
    void unknownOptionsAndBadPortsAreRefused() {
        assertThat(mac.install("--sudo").exit()).isEqualTo(64);
        Result badPort = mac.install("--dry-run", "--port", "77a");
        assertThat(badPort.exit()).isEqualTo(1);
        assertThat(badPort.err()).contains("port must be a number");
        assertThat(mac.install("--dry-run", "--port", "70000").exit()).isEqualTo(1);
        assertThat(mac.launchctlCalls()).isEmpty();
    }

    @Test
    void neitherScriptUsesSudo() {
        for (String script : List.of("ops/install.sh", "ops/uninstall.sh")) {
            assertThat(FakeMac.read(Shell.REPO.resolve(script))).doesNotContainPattern("(?m)^[^#]*\\bsudo\\b");
        }
    }

    @Test
    void uninstallRemovesTheAgentAndTheAppAndKeepsTheData() throws IOException {
        assertThat(mac.install("--jar", BootJar.full().toString(), "--no-wait").exit())
                .isZero();
        Files.writeString(mac.skeptic().resolve("skeptic.db"), "data");
        Files.writeString(mac.skeptic().resolve("logs/skeptic.log"), "log");

        Map<String, String> before = tree(mac.root);
        Result dryRun = mac.uninstall("--dry-run");
        assertThat(dryRun.exit()).as("%s", dryRun).isZero();
        assertThat(dryRun.out()).contains("would remove " + mac.plist()).endsWith("Dry run: nothing was changed\n");
        assertThat(tree(mac.root)).isEqualTo(before);

        Result result = mac.uninstall();

        assertThat(result.exit()).as("%s", result).isZero();
        assertThat(mac.plist()).doesNotExist();
        assertThat(mac.skeptic().resolve("app")).doesNotExist();
        assertThat(mac.skeptic().resolve("skeptic.db")).hasContent("data");
        assertThat(mac.skeptic().resolve("logs/skeptic.log")).hasContent("log");
        assertThat(mac.skeptic().resolve("config")).exists();
        assertThat(mac.launchctlCalls())
                .endsWith("launchctl bootout gui/UID/dev.joao.skeptic", "launchctl print gui/UID/dev.joao.skeptic");

        Result again = mac.uninstall();
        assertThat(again.exit()).as("uninstall twice: %s", again).isZero();
    }

    // ------------------------------------------------------------------ helpers

    /** Every file and directory under {@code dir} (except the launchctl and gradlew logs) with a content hash. */
    private static Map<String, String> tree(Path dir) {
        try (Stream<Path> paths = Files.walk(dir)) {
            Map<String, String> tree = new TreeMap<>();
            for (Path p : paths.toList()) {
                String name = dir.relativize(p).toString();
                if (name.endsWith(".log") && !name.contains(".skeptic")) {
                    continue;
                }
                tree.put(name, Files.isRegularFile(p) ? sha256(p) + Files.getLastModifiedTime(p) : "dir");
            }
            return tree;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String sha256(Path file) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (var in = Files.newInputStream(file)) {
                byte[] buffer = new byte[1 << 16];
                int n;
                while ((n = in.read(buffer)) > 0) {
                    digest.update(buffer, 0, n);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The top-level dict of a plist, without fetching its DTD. */
    private static Map<String, Node> plist(Path file) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        factory.setExpandEntityReferences(false);
        Element root = factory.newDocumentBuilder().parse(file.toFile()).getDocumentElement();
        assertThat(root.getNodeName()).isEqualTo("plist");
        return dict(elements(root).getFirst());
    }

    private static Map<String, Node> dict(Node dict) {
        assertThat(dict.getNodeName()).isEqualTo("dict");
        List<Element> children = elements(dict);
        Map<String, Node> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < children.size(); i += 2) {
            assertThat(children.get(i).getNodeName()).isEqualTo("key");
            map.put(children.get(i).getTextContent(), children.get(i + 1));
        }
        return map;
    }

    private static List<String> strings(Node array) {
        assertThat(array.getNodeName()).isEqualTo("array");
        return elements(array).stream().map(InstallScriptTest::text).toList();
    }

    private static String text(Node node) {
        assertThat(node.getNodeName()).isEqualTo("string");
        return node.getTextContent();
    }

    private static List<Element> elements(Node parent) {
        List<Element> elements = new ArrayList<>();
        for (Node n = parent.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (n instanceof Element e) {
                elements.add(e);
            }
        }
        return elements;
    }
}
