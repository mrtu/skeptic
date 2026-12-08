package dev.joao.skeptic.reviewfile.edit;

import static dev.joao.skeptic.reviewfile.edit.EditFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;

import dev.joao.skeptic.reviewfile.Block;
import dev.joao.skeptic.reviewfile.FindingBlock;
import dev.joao.skeptic.reviewfile.LogEntryBlock;
import dev.joao.skeptic.reviewfile.MetadataBlock;
import dev.joao.skeptic.reviewfile.ReviewFile;
import dev.joao.skeptic.reviewfile.SectionBlock;
import dev.joao.skeptic.reviewfile.UnknownBlock;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;

/**
 * A whole export pass changes only the blocks it targets. Every other block, unknown content included, is
 * written back byte for byte, in the same order.
 */
class TargetedDiffTest {

    @Test
    void anExportPassChangesOnlyTheTargetedBlocks() throws IOException {
        ReviewFile file = load(PR_201);

        ReviewFile edited = Passes.export(file, LogEntryKind.HUMAN_PASS);

        List<Block> removed = removed(file, edited);
        List<Block> added = added(file, edited);
        assertThat(removed)
                .extracting(TargetedDiffTest::describe)
                .containsExactly(
                        "metadata",
                        "finding 201-W1",
                        "finding 201-W2",
                        "section #### Suggestions",
                        "finding 201-S1",
                        "section #### Nitpicks",
                        "finding 201-N1");
        assertThat(added)
                .extracting(TargetedDiffTest::describe)
                .containsExactly(
                        "metadata", "finding 201-W1", "finding 201-W2", "finding 201-W3", "log entry human pass");

        // The untouched blocks are the same objects' text, in order, and the output is exactly them plus
        // the edited blocks
        List<Block> kept = new ArrayList<>(file.blocks());
        kept.removeAll(removed);
        List<Block> keptAfter = new ArrayList<>(edited.blocks());
        keptAfter.removeAll(added);
        assertThat(keptAfter).isEqualTo(kept);
        assertThat(kept)
                .extracting(TargetedDiffTest::describe)
                .contains(
                        "section ## Design notes",
                        "unknown",
                        "log entry initial review",
                        "section ## Not verified",
                        "section ## Verdict");
        assertStable(edited);

        assertThat(text(edited)).isEqualTo(golden("edit/NO-ISSUE_pr_201_export.md"));
    }

    @Test
    void anOperationThatIsRefusedChangesNothing() {
        ReviewFile file = load(PR_201);
        String before = text(file);

        EditResult<ReviewFile> result = ReviewFileEditor.appendLogEntry(file, entry(LogEntryKind.RE_REVIEW, List.of()));

        assertThat(result.isApplied()).isFalse();
        assertThat(text(file)).isEqualTo(before);
    }

    private static String describe(Block block) {
        return switch (block) {
            case MetadataBlock _ -> "metadata";
            case FindingBlock f -> "finding " + f.id();
            case SectionBlock s -> "section " + s.heading().strip();
            case LogEntryBlock l -> "log entry " + l.kind();
            case UnknownBlock _ -> "unknown";
            default -> block.getClass().getSimpleName();
        };
    }

    private static String golden(String resource) throws IOException {
        try (InputStream in = TargetedDiffTest.class.getResourceAsStream("/" + resource)) {
            if (in == null) {
                Path dump = Path.of("build", resource);
                Files.createDirectories(Objects.requireNonNull(dump.getParent()));
                Files.writeString(dump, text(Passes.export(load(PR_201), LogEntryKind.HUMAN_PASS)));
                throw new AssertionError("missing golden " + resource + ", actual written to " + dump.toAbsolutePath());
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
