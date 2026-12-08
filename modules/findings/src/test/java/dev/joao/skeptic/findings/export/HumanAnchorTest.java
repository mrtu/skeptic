package dev.joao.skeptic.findings.export;

import static dev.joao.skeptic.findings.export.ExportFixture.PR;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.core.InfrastructureException;
import dev.joao.skeptic.core.model.Anchor;
import dev.joao.skeptic.core.model.FindingFileId;
import dev.joao.skeptic.core.model.LineRange;
import dev.joao.skeptic.core.model.Severity;
import dev.joao.skeptic.findings.FindingsModule;
import dev.joao.skeptic.findings.anchors.AnchorService;
import dev.joao.skeptic.findings.anchors.AnchorStatus;
import dev.joao.skeptic.findings.anchors.DerivedAnchor;
import dev.joao.skeptic.findings.anchors.Heads;
import dev.joao.skeptic.findings.anchors.RemappedAnchor;
import dev.joao.skeptic.findings.anchors.WhereAnchors;
import dev.joao.skeptic.findings.edits.PendingEdit;
import dev.joao.skeptic.reviewfile.Finding;
import dev.joao.skeptic.reviewfile.LogEntry;
import dev.joao.skeptic.reviewfile.ReviewFileParser;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A human finding keeps the anchor the user stated while its {@code Where} is unchanged (wave M2b review, E-2): the
 * export stores the {@code Where} it wrote as {@code merged_where}, so the next merge carries the stated anchor
 * rather than reading the {@code Where} again at the head of the {@code human pass} entry.
 */
class HumanAnchorTest {
    @TempDir
    Path dir;

    private ExportFixture f;

    @AfterEach
    void close() {
        if (f != null) {
            f.close();
        }
    }

    /** Records the findings whose Where is read, and carries every anchor where it is. */
    private static final class Recording implements AnchorService {
        final List<FindingFileId> derived = new ArrayList<>();

        @Override
        public WhereAnchors anchorFromFile(
                Finding finding, List<LogEntry> log, Optional<Finding> previous, Heads current) {
            derived.add(finding.id());
            throw new InfrastructureException("not read in this test");
        }

        @Override
        public Optional<LogEntry> lastChange(Finding finding, List<LogEntry> log, Optional<Finding> previous) {
            return Optional.empty();
        }

        @Override
        public RemappedAnchor remap(Anchor anchor, Heads to) {
            return new RemappedAnchor(anchor, AnchorStatus.MAPPED, Optional.of(new DerivedAnchor(anchor, "quoted")));
        }

        @Override
        public <K> Map<K, List<RemappedAnchor>> remapAll(Map<K, List<Anchor>> anchors, Heads to) {
            Map<K, List<RemappedAnchor>> out = new LinkedHashMap<>();
            anchors.forEach((k, v) -> out.put(k, remap(v, to)));
            return out;
        }
    }

    @Test
    void anAddedFindingKeepsItsStatedAnchorThroughTheNextMerge() {
        f = new ExportFixture(dir);
        PendingEdit add = f.add(Severity.WARNING, "Loader reads twice");
        f.exporter(new DocumentedRulesLint()).export(ExportRequest.humanPass(PR, f.reviewFile, f.job()));
        assertThat(f.column(add.finding(), "merged_where"))
                .contains("src/main/java/io/example/settings/SettingsCache.java:5-6");

        Recording anchors = new Recording();
        var view = ReviewFileParser.create()
                .parse(f.reviewFile)
                .file()
                .orElseThrow()
                .buildView();
        FindingsModule.merger(f.db.dataSource(), f.ids, anchors).mergeAndPersist(PR, view, f.job());

        assertThat(anchors.derived).doesNotContain(FindingFileId.parse("301-W4").orElseThrow());
        assertThat(f.jdbc()
                        .sql("SELECT commit_sha, line_start, line_end FROM finding_anchor WHERE finding_key = ?")
                        .param(add.finding().value())
                        .query((rs, row) -> rs.getString(1) + ":" + LineRange.of(rs.getInt(2), rs.getInt(3)))
                        .list())
                .containsExactly(f.head().hex() + ":" + LineRange.of(5, 6));
    }
}
