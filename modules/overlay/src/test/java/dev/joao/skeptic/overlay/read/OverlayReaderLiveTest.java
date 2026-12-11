package dev.joao.skeptic.overlay.read;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.core.testing.InMemoryCodeFacts;
import dev.joao.skeptic.core.testing.InMemoryGit;
import dev.joao.skeptic.core.testing.MutableClock;
import dev.joao.skeptic.core.testing.RepoSpec;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * The reader over the user's real overlay, read only. Skipped unless run with {@code ./gradlew :overlay:liveTest}.
 *
 * <p>{@code SKEPTIC_OVERLAY_REPOS} (default {@code ~/IdeaProjects/repo-overlays}) holds one directory per upstream
 * repository. {@code SKEPTIC_OVERLAY_CHECKOUT} (default {@code ~/IdeaProjects/netspring-extra/_repo_overlays/netspring})
 * is the netspring checkout with its {@code .ai/} files, which Skeptic reads. Nothing is written to either, and
 * nothing read is kept.
 */
@Tag("live")
class OverlayReaderLiveTest {
    private static final Path HOME = Paths.get(System.getProperty("user.home"));
    private static final Path REPOS = path("SKEPTIC_OVERLAY_REPOS", HOME.resolve("IdeaProjects/repo-overlays"));
    private static final Path CHECKOUT =
            path("SKEPTIC_OVERLAY_CHECKOUT", HOME.resolve("IdeaProjects/netspring-extra/_repo_overlays/netspring"));

    private static final Pattern PACKAGE = Pattern.compile("^package\\s+([\\w.]+)\\s*;", Pattern.MULTILINE);

    private final InMemoryGit git = InMemoryGit.of(
            RepoSpec.builder().commit("c", List.of(), Map.of("x", "x\n")).build());
    private final CommitSha viewed = git.sha("c");

    private OverlayReader reader(Path checkout) {
        return new OverlayReader(checkout, git, new InMemoryCodeFacts(), new MutableClock());
    }

    @Test
    void findsEveryModuleOfEveryRepository() throws IOException {
        assumeTrue(Files.isDirectory(REPOS), "no overlay repository at " + REPOS);
        int found = 0;
        int expected = 0;
        try (Stream<Path> repos = Files.list(REPOS)) {
            for (Path repo : repos.filter(Files::isDirectory).sorted().toList()) {
                int metas = metaFiles(repo);
                if (metas == 0) {
                    continue;
                }
                OverlayReader reader = reader(repo);
                int modules = reader.modules().size();
                System.out.printf(
                        "live overlay: %s has %d modules, %d load errors%n",
                        repo.getFileName(), modules, reader.status().errors().size());
                reader.status().errors().stream()
                        .limit(5)
                        .forEach(e -> System.out.printf("  %s: %s%n", e.file(), e.message()));
                assertThat(modules).as(repo.getFileName().toString()).isEqualTo(metas);
                found += modules;
                expected += metas;
            }
        }
        System.out.printf("live overlay: %d modules in all%n", found);
        assertThat(found).isEqualTo(expected).isGreaterThanOrEqualTo(152);
    }

    @Test
    void joinsMostJavaEntriesOfTheNetspringCheckout() throws IOException {
        assumeTrue(Files.isDirectory(CHECKOUT.resolve(".ai")), "no netspring overlay checkout at " + CHECKOUT);
        OverlayReader reader = reader(CHECKOUT);
        List<String> modules = reader.modules();
        int java = 0;
        int joined = 0;
        int missingFile = 0;
        for (String module : modules) {
            for (OverlayEntry e : reader.entries(module)) {
                if (e.file().filter(RepoPath::isJava).isEmpty()) {
                    continue;
                }
                java++;
                Path source = CHECKOUT.resolve(e.file().get().value());
                if (!Files.isRegularFile(source)) {
                    missingFile++;
                    continue;
                }
                if (e.joinable() && joins(reader, e, Files.readString(source))) {
                    joined++;
                }
            }
        }
        System.out.printf(
                "live overlay: netspring checkout has %d modules, %d Java entries, %d joined by name to a"
                        + " declaration in their file, %d naming a file that is not there%n",
                modules.size(), java, joined, missingFile);
        assertThat(modules).hasSizeGreaterThanOrEqualTo(42).contains(".", "polymon", "polymon/handlers");
        assertThat(joined).as("most Java entries").isGreaterThan(java * 8 / 10);
    }

    /**
     * Whether the entry's file declares its innermost type (and holds its member), and the reader's own join finds the
     * entry again from the symbol id built from the file's package and the entry's name.
     */
    private boolean joins(OverlayReader reader, OverlayEntry e, String source) {
        Matcher pkg = PACKAGE.matcher(source);
        if (!pkg.find()) {
            return false;
        }
        String[] segments = e.name().split("\\.");
        int start = segments.length > 1 && segments[0].matches("[a-z][a-z0-9]*") ? 1 : 0;
        boolean member =
                !List.of("class", "interface", "enum", "record", "annotation").contains(e.kind());
        int typesEnd = member ? segments.length - 1 : segments.length;
        if (typesEnd <= start) {
            return false;
        }
        String innermost = segments[typesEnd - 1];
        if (!Pattern.compile("\\b(class|interface|enum|record|@interface)\\s+" + Pattern.quote(innermost) + "\\b")
                .matcher(source)
                .find()) {
            return false;
        }
        String memberName = e.kind().equals("constructor") ? "<init>" : member ? segments[segments.length - 1] : "";
        if (member && !memberName.equals("<init>") && !source.contains(memberName)) {
            return false;
        }
        String type = pkg.group(1) + "." + String.join("$", List.of(segments).subList(start, typesEnd));
        SymbolId id = SymbolId.of(memberName.isEmpty() ? type : type + "#" + memberName + "()");
        Optional<SymbolOverlay> back = reader.symbol(id, viewed).stream()
                .filter(o -> o.overlaySymbol().equals(e.name()) && o.module().equals(e.module()))
                .findFirst();
        return back.isPresent();
    }

    private static Path path(String variable, Path fallback) {
        String value = System.getenv(variable);
        return value == null || value.isBlank() ? fallback : Paths.get(value);
    }

    private static int metaFiles(Path repo) throws IOException {
        try (Stream<Path> files = Files.walk(repo)) {
            return (int) files.filter(p -> p.endsWith(Paths.get(".ai", "meta.json")))
                    .filter(p -> !p.toString().contains("/node_modules/"))
                    .count();
        }
    }
}
