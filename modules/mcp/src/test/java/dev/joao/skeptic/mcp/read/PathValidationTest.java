package dev.joao.skeptic.mcp.read;

import static org.junit.jupiter.api.Assertions.*;

import dev.joao.skeptic.mcp.internal.read.PathValidator;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Tests for path validation against traversal and injection attacks. */
class PathValidationTest {
    @Test
    void validPathsAreAccepted() {
        assertValid("src/main/java/Foo.java");
        assertValid("README.md");
        assertValid("module/sub/file.txt");
    }

    @Test
    void parentDirectoryTraversalIsRejected() {
        assertInvalid("../etc/passwd");
        assertInvalid("src/../../etc/passwd");
        assertInvalid("a/..");
    }

    @Test
    void twoDotsInsideANameAreNotAParentReference() {
        assertValid("a..b.txt");
        assertValid("src/v1..v2/notes.md");
    }

    @Test
    void absolutePathsAreRejected() {
        assertInvalid("/etc/passwd");
        assertInvalid("/usr/bin/ls");
    }

    @Test
    void optionLikePathsAreRejected() {
        assertInvalid("-rf");
        assertInvalid("--help");
        assertInvalid("-e malicious");
    }

    @Test
    void aBackslashIsAnOrdinaryCharacterAsInRepoPath() {
        // one policy with RepoPath (F1-1): git stores a\b.txt as one name, and paths are read from git objects, so
        // a backslash never separates anything. "..\x" is one segment of that name, not a parent reference
        assertValid("src\\main\\Foo.java");
        assertValid("a\\b.txt");
        assertValid("..\\windows\\system32");
    }

    @Test
    void unicodeLineSeparatorsBidiControlsAndZeroWidthCharactersAreRejected() {
        // F3-6: before, only ISO control characters were refused
        for (String bad : java.util.List.of(
                "a\u2028b.java", // line separator
                "a\u2029b.java", // paragraph separator
                "src/\u202Egnp.exe", // right-to-left override
                "a\u2066b\u2069.java", // left-to-right isolate
                "a\u200Eb", // left-to-right mark
                "a\u061Cb", // Arabic letter mark
                "a\u200Bb.java", // zero-width space
                "a\u200Db.java", // zero-width joiner
                "\uFEFFa.java", // byte order mark
                "a\u2060b", // word joiner
                "a\u00ADb", // soft hyphen
                "a\uD800b", // unpaired surrogate
                "a\u0085b")) { // next line, an ISO control
            Optional<ToolResult> result = PathValidator.validatePath(bad);
            assertTrue(
                    result.isPresent(),
                    "Path should be invalid: " + bad.codePoints().boxed().toList());
            ToolResult.ToolError error = (ToolResult.ToolError) result.get();
            assertEquals("invalid_path", error.code());
            assertFalse(error.message().contains(bad), "the path is not echoed");
        }
        Optional<ToolResult> rlo = PathValidator.validatePath("src/\u202Egnp.exe");
        assertTrue(((ToolResult.ToolError) rlo.orElseThrow()).message().contains("U+202E"));
    }

    @Test
    void visibleNonAsciiCharactersStayValid() {
        assertValid("café/naïve.txt");
        assertValid("docs/日本語.md");
        assertValid("emoji/\uD83D\uDE00.txt");
        assertValid("a b/c d.txt");
    }

    @Test
    void nullBytesAreRejected() {
        assertInvalid("file.txt\0.sh");
    }

    @Test
    void emptyPathIsRejected() {
        assertInvalid("");
    }

    @Test
    void grepPatternValidation() {
        // Valid patterns
        assertValidPattern("function");
        assertValidPattern("class.*Test");

        // Invalid: option-like
        assertInvalidPattern("-rf");
        assertInvalidPattern("--delete-all");

        // Empty pattern rejected
        assertInvalidPattern("");
    }

    @Test
    void globValidation() {
        // Valid globs
        assertValidGlob("*.java");
        assertValidGlob("src/**/*.java");

        // Invalid: option-like
        assertInvalidGlob("-rf");

        // Invalid: parent traversal
        assertInvalidGlob("../**/*.java");

        // Empty glob is OK (means all files)
        assertValidGlob("");
    }

    private void assertValid(String path) {
        Optional<ToolResult> result = PathValidator.validatePath(path);
        assertTrue(result.isEmpty(), "Path should be valid: " + path);
    }

    private void assertInvalid(String path) {
        Optional<ToolResult> result = PathValidator.validatePath(path);
        assertTrue(result.isPresent(), "Path should be invalid: " + path);
        assertInstanceOf(ToolResult.ToolError.class, result.get());
    }

    private void assertValidPattern(String pattern) {
        Optional<ToolResult> result = PathValidator.validateGrepPattern(pattern);
        assertTrue(result.isEmpty(), "Pattern should be valid: " + pattern);
    }

    private void assertInvalidPattern(String pattern) {
        Optional<ToolResult> result = PathValidator.validateGrepPattern(pattern);
        assertTrue(result.isPresent(), "Pattern should be invalid: " + pattern);
    }

    private void assertValidGlob(String glob) {
        Optional<ToolResult> result = PathValidator.validateGlob(glob);
        assertTrue(result.isEmpty(), "Glob should be valid: " + glob);
    }

    private void assertInvalidGlob(String glob) {
        Optional<ToolResult> result = PathValidator.validateGlob(glob);
        assertTrue(result.isPresent(), "Glob should be invalid: " + glob);
    }
}
