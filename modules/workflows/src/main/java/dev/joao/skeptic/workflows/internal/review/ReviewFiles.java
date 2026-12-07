package dev.joao.skeptic.workflows.internal.review;

import dev.joao.skeptic.core.model.PrNumber;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** File helpers of the review job: review file names, hashes, the skill version, copies and {@code mcp.json}. */
public final class ReviewFiles {
    private static final Pattern SKILL_VERSION = Pattern.compile("Skill version:\\s*(\\d{4}-\\d{2}-\\d{2})");
    private static final ObjectMapper JSON = new ObjectMapper();

    private ReviewFiles() {}

    /**
     * True for the review file name of {@code pr}: {@code <issue>_pr_<N>_review.md}, where the issue part is letters,
     * digits, dots, dashes or underscores. Names are compared exactly, so nothing else in {@code work/review} (or a name
     * with a path in it) can be promoted.
     */
    public static boolean isReviewFileName(String name, PrNumber pr) {
        return name.matches("[A-Za-z0-9][A-Za-z0-9._-]*_pr_" + pr.value() + "_review\\.md");
    }

    /** A review file on disk at job start. */
    public static final class ExistingReview {
        private final String name;
        private final byte[] bytes;

        public ExistingReview(String name, byte[] bytes) {
            this.name = name;
            this.bytes = bytes.clone();
        }

        public String name() {
            return name;
        }

        public byte[] bytes() {
            return bytes.clone();
        }
    }

    /** The review file of {@code pr} in {@code reviewsDir}, if one exists. Several candidates is an error. */
    public static Optional<ExistingReview> existing(Path reviewsDir, PrNumber pr) throws IOException {
        if (!Files.isDirectory(reviewsDir)) {
            return Optional.empty();
        }
        List<Path> matches;
        try (Stream<Path> files = Files.list(reviewsDir)) {
            matches = files.filter(p -> isReviewFileName(p.getFileName().toString(), pr))
                    .sorted()
                    .toList();
        }
        if (matches.isEmpty()) {
            return Optional.empty();
        }
        if (matches.size() > 1) {
            throw new AmbiguousReviewFile("PR " + pr.value() + " has several review files in " + reviewsDir + ": "
                    + matches.stream().map(p -> p.getFileName().toString()).toList());
        }
        Path path = matches.getFirst();
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new AmbiguousReviewFile("the review file " + path + " is not a regular file");
        }
        return Optional.of(new ExistingReview(path.getFileName().toString(), Files.readAllBytes(path)));
    }

    /** More than one review file for a PR, or one that is not a regular file. */
    public static final class AmbiguousReviewFile extends IOException {
        private static final long serialVersionUID = 1L;

        AmbiguousReviewFile(String message) {
            super(message);
        }
    }

    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    /** The {@code Skill version: YYYY-MM-DD} the skill's {@code SKILL.md} declares. */
    public static Optional<String> skillVersion(Path skillDir) throws IOException {
        Path skill = skillDir.resolve("SKILL.md");
        if (!Files.isRegularFile(skill)) {
            return Optional.empty();
        }
        Matcher matcher = SKILL_VERSION.matcher(Files.readString(skill, StandardCharsets.UTF_8));
        return matcher.find() ? Optional.of(matcher.group(1)) : Optional.empty();
    }

    /**
     * Copies the regular files and directories under {@code from} into {@code to}. A symbolic link fails the copy:
     * replay data is never followed out of its directory.
     */
    public static void copyTree(Path from, Path to) throws IOException {
        try (Stream<Path> paths = Files.walk(from)) {
            for (Path source : paths.sorted().toList()) {
                Path target = to.resolve(from.relativize(source).toString());
                if (Files.isSymbolicLink(source)) {
                    throw new IOException("replay data contains a symbolic link: " + from.relativize(source));
                }
                if (Files.isDirectory(source, LinkOption.NOFOLLOW_LINKS)) {
                    Files.createDirectories(target);
                } else if (Files.isRegularFile(source, LinkOption.NOFOLLOW_LINKS)) {
                    Files.copy(source, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
    }

    /** Deletes {@code dir} and everything under it, without following links. Missing is fine. */
    public static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(dir)) {
            for (Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    /**
     * Writes {@code control/mcp.json} for a resumed run, which needs a fresh token (the first one was revoked when the
     * job stopped). Same shape as the run directory builder's: {@code mcpServers.skeptic} with the bearer header,
     * created owner-only.
     */
    public static void writeMcpConfig(Path file, String url, String token) throws IOException {
        ObjectNode root = JSON.createObjectNode();
        ObjectNode skeptic = root.putObject("mcpServers").putObject("skeptic");
        skeptic.put("type", "http");
        skeptic.put("url", url);
        skeptic.putObject("headers").put("Authorization", "Bearer " + token);
        Files.deleteIfExists(file);
        Files.createFile(file, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        Files.writeString(file, JSON.writerWithDefaultPrettyPrinter().writeValueAsString(root), StandardCharsets.UTF_8);
    }
}
