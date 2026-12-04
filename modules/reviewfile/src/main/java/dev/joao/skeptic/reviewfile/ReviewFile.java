package dev.joao.skeptic.reviewfile;

import dev.joao.skeptic.reviewfile.internal.ReviewFileViewBuilder;
import java.util.List;

/**
 * A parsed review file from the {@code /code-review} skill. Preserves the original structure as a
 * list of blocks, allowing round-trip serialisation that is byte-identical to the input.
 *
 * <p>The blocks represent the file's sections and content in order. Unknown sections and content
 * are preserved verbatim.
 *
 * @param blocks the blocks that make up the file, in document order
 */
public record ReviewFile(List<Block> blocks) {
    public ReviewFile {
        blocks = List.copyOf(blocks);
    }

    /**
     * Build a typed view over this review file, extracting structured metadata, findings and log
     * entries.
     *
     * @return the typed view with any parse problems encountered
     */
    public ReviewFileView buildView() {
        return ReviewFileViewBuilder.build(this);
    }
}
