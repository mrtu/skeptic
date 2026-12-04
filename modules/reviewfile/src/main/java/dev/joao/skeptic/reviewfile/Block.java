package dev.joao.skeptic.reviewfile;

/**
 * A block in a review file. Blocks represent headings and their content, preserving the original
 * text byte-for-byte to enable round-trip serialisation.
 *
 * <p>Use pattern matching or {@code instanceof} checks to handle specific block types such as
 * {@link MetadataBlock}, {@link FindingBlock} and {@link LogEntryBlock}.
 */
public sealed interface Block
        permits TitleBlock,
                MetadataBlock,
                SectionBlock,
                FindingBlock,
                LogEntryBlock,
                DispositionTableBlock,
                UnknownBlock {}
