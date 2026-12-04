package dev.joao.skeptic.reviewfile;

import dev.joao.skeptic.reviewfile.internal.ReviewFileWriterImpl;
import java.io.IOException;
import java.nio.file.Path;

/**
 * Writer for review files. Serialises a {@link ReviewFile} back to bytes, using the preserved raw
 * text from each block to ensure byte-identical round-trip output.
 */
public interface ReviewFileWriter {

    /**
     * Write a review file to bytes.
     *
     * @param file the review file to write
     * @return the complete file content as bytes
     */
    byte[] write(ReviewFile file);

    /**
     * Write a review file to a path.
     *
     * @param file the review file to write
     * @param path the destination path
     * @throws IOException if writing fails
     */
    void write(ReviewFile file, Path path) throws IOException;

    /**
     * Create a new writer instance.
     *
     * @return a new writer
     */
    static ReviewFileWriter create() {
        return new ReviewFileWriterImpl();
    }
}
