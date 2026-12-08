package dev.joao.skeptic.findings.anchors;

import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.reviewfile.Finding;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Resolution rate of {@code Where} over the user's real review files, read in place and never copied. Prints counts
 * only: no path, title or text from a file.
 *
 * <p>The corpus has no git, so a PR's changed files are approximated by the paths with a {@code /} that the review
 * names anywhere in its text. A basename then resolves only when the same file is also written in full somewhere in
 * the review, so the basename and resolution figures are a lower bound. The parse figures are exact.
 */
@Tag("corpus")
class WhereCorpusTest {
    private static final Path DEFAULT_DIR =
            Path.of(System.getProperty("user.home"), "IdeaProjects/netspring-extra/_investigations/pr-analysis");

    private static Path corpusDir() {
        String env = System.getenv("SKEPTIC_CORPUS_DIR");
        return env == null || env.isBlank() ? DEFAULT_DIR : Path.of(env);
    }

    /** Counts over the corpus. */
    private static final class Counts {
        int files;
        int findings;
        int withWhere;
        int wrapped;
        int parsed;
        int anchorable;
        int locations;
        int withLines;
        int fullPaths;
        int basenames;
        int basenameResolved;
        int basenameAmbiguous;
        int basenameAbsent;

        double rate(int part, int whole) {
            return whole == 0 ? 0 : 100.0 * part / whole;
        }
    }

    @Test
    void resolutionRate() throws IOException {
        Path dir = corpusDir();
        Assumptions.assumeTrue(Files.isDirectory(dir), "corpus not found, set SKEPTIC_CORPUS_DIR");
        List<Path> files;
        try (Stream<Path> list = Files.list(dir)) {
            files = list.filter(p -> p.getFileName().toString().endsWith("_review.md"))
                    .sorted()
                    .toList();
        }
        assertThat(files).as("review files in the corpus").isNotEmpty();

        ReviewFileParser parser = ReviewFileParser.create();
        Counts c = new Counts();
        for (Path file : files) {
            Optional<ReviewFile> parsed = parser.parse(file).file();
            if (parsed.isEmpty()) {
                continue;
            }
            c.files++;
            List<Finding> findings = parsed.get().buildView().findings();
            List<List<WhereLocation>> perFinding = new ArrayList<>();
            Set<RepoPath> changed = new LinkedHashSet<>();
            // Every full path the review names anywhere stands in for the PR's changed files. Read line by
            // line, as a whole file is longer than a Where may be
            Files.readString(file)
                    .lines()
                    .flatMap(line -> WhereLocation.parse(line).stream())
                    .filter(l -> l.path().contains("/"))
                    .forEach(l -> changed.add(RepoPath.of(l.path())));
            for (Finding f : findings) {
                perFinding.add(f.where().map(WhereLocation::parse).orElse(List.of()));
            }
            for (int i = 0; i < findings.size(); i++) {
                count(c, findings.get(i), perFinding.get(i), changed);
            }
        }

        System.out.printf(
                Locale.ROOT,
                "Where corpus: %d files, %d findings, %d with Where (%d wrapped onto more lines)%n",
                c.files,
                c.findings,
                c.withWhere,
                c.wrapped);
        System.out.printf(
                Locale.ROOT,
                "  parsed: %d findings with a location (%.1f%%), %d locations, %d with lines, %d full paths, %d basenames%n",
                c.parsed,
                c.rate(c.parsed, c.withWhere),
                c.locations,
                c.withLines,
                c.fullPaths,
                c.basenames);
        System.out.printf(
                Locale.ROOT,
                "  basenames: %d resolved, %d ambiguous, %d absent (lower bound, changed files approximated)%n",
                c.basenameResolved,
                c.basenameAmbiguous,
                c.basenameAbsent);
        System.out.printf(
                Locale.ROOT,
                "  resolution rate: %d of %d findings with Where have a resolved location with lines (%.1f%%)%n",
                c.anchorable,
                c.withWhere,
                c.rate(c.anchorable, c.withWhere));

        // Regression floors, a little under the rates measured when FIN-2 was written
        assertThat(c.rate(c.parsed, c.withWhere)).as("parse rate").isGreaterThan(95.0);
        assertThat(c.rate(c.anchorable, c.withWhere)).as("resolution rate").isGreaterThan(70.0);
    }

    private static void count(Counts c, Finding f, List<WhereLocation> locations, Set<RepoPath> changed) {
        c.findings++;
        if (f.where().isEmpty()) {
            return;
        }
        c.withWhere++;
        String where = f.where().get().strip();
        if (where.endsWith(",") || where.endsWith(";") || where.endsWith("and")) {
            c.wrapped++;
        }
        if (!locations.isEmpty()) {
            c.parsed++;
        }
        boolean anchorable = false;
        for (WhereLocation l : locations) {
            c.locations++;
            if (l.hasLines()) {
                c.withLines++;
            }
            PathResolution r = PathResolution.within(l.path(), changed);
            if (l.path().contains("/")) {
                c.fullPaths++;
            } else {
                c.basenames++;
                switch (r) {
                    case PathResolution.Resolved unused -> c.basenameResolved++;
                    case PathResolution.Ambiguous unused -> c.basenameAmbiguous++;
                    case PathResolution.Absent unused -> c.basenameAbsent++;
                }
            }
            if (l.hasLines() && r instanceof PathResolution.Resolved) {
                anchorable = true;
            }
        }
        if (anchorable) {
            c.anchorable++;
        }
    }
}
