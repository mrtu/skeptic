package dev.joao.skeptic.reviewfile.internal;

import dev.joao.skeptic.reviewfile.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** Implementation of {@link ReviewFileWriter}. */
public final class ReviewFileWriterImpl implements ReviewFileWriter {

    @Override
    public byte[] write(ReviewFile file) {
        StringBuilder result = new StringBuilder();

        for (Block block : file.blocks()) {
            String rawText = extractRawText(block);
            result.append(rawText);
        }

        return result.toString().getBytes(StandardCharsets.UTF_8);
    }

    @Override
    public void write(ReviewFile file, Path path) throws IOException {
        byte[] bytes = write(file);
        Files.write(path, bytes);
    }

    private String extractRawText(Block block) {
        return switch (block) {
            case TitleBlock t -> t.rawText();
            case MetadataBlock m -> m.rawText();
            case SectionBlock s -> s.heading() + s.body();
            case FindingBlock f -> f.rawText();
            case LogEntryBlock l -> l.rawText();
            case DispositionTableBlock d -> d.rawText();
            case UnknownBlock u -> u.rawText();
        };
    }
}
