package dev.joao.skeptic.overlay.internal.propose;

import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.overlay.internal.read.SafeFiles;
import dev.joao.skeptic.overlay.propose.CheckoutHead;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Optional;
import java.util.regex.Pattern;

/** {@link CheckoutHead} read from the checkout's {@code .git} directory, bounded and never through a link out. */
public final class GitHeadFile implements CheckoutHead {
    private static final long MAX_HEAD_BYTES = 4_096;
    private static final long MAX_PACKED_REFS_BYTES = 8L * 1024 * 1024;
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}");
    private static final Pattern REF = Pattern.compile("refs/[A-Za-z0-9._/-]{1,240}");

    private final SafeFiles small;
    private final SafeFiles large;

    public GitHeadFile(Path checkout) {
        this.small = new SafeFiles(checkout, MAX_HEAD_BYTES);
        this.large = new SafeFiles(checkout, MAX_PACKED_REFS_BYTES);
    }

    @Override
    public Optional<CommitSha> head() {
        Optional<String> head = text(small, ".git/HEAD").map(String::strip);
        if (head.isEmpty()) {
            return Optional.empty();
        }
        String value = head.get();
        if (SHA.matcher(value).matches()) {
            return Optional.of(CommitSha.of(value));
        }
        if (!value.startsWith("ref: ")) {
            return Optional.empty();
        }
        String ref = value.substring("ref: ".length()).strip();
        if (!REF.matcher(ref).matches() || ref.contains("..")) {
            return Optional.empty();
        }
        Optional<String> loose = text(small, ".git/" + ref).map(String::strip);
        if (loose.isPresent()) {
            return loose.filter(s -> SHA.matcher(s).matches()).map(CommitSha::of);
        }
        return text(large, ".git/packed-refs")
                .flatMap(packed -> packed.lines()
                        .filter(line -> line.endsWith(" " + ref))
                        .map(line -> line.substring(0, line.indexOf(' ')))
                        .filter(s -> SHA.matcher(s).matches())
                        .map(CommitSha::of)
                        .findFirst());
    }

    private static Optional<String> text(SafeFiles files, String relative) {
        return files.read(relative) instanceof SafeFiles.Content content
                ? Optional.of(new String(content.bytes(), StandardCharsets.UTF_8))
                : Optional.empty();
    }
}
