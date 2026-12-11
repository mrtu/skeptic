package dev.joao.skeptic.core.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Random;
import java.util.stream.Stream;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/** The text form against the shared vectors, and the properties the vectors cannot list one by one. */
class CodeRefsTest {

    private static final CommitSha SHA = CommitSha.of("3f9c0a7b5e2d4c6f8a1b3d5e7f9a0b2c4d6e8f1a");
    private static final String PREFIX = "skeptic:" + SHA.hex() + ":h:";

    @TestFactory
    Stream<DynamicTest> validVectorsParseToTheirRefAndFormatBack() {
        return CodeRefVectors.valid().stream()
                .map(v -> DynamicTest.dynamicTest(v.name(), () -> {
                    CodeRef expected = CodeRefVectors.build(v.ref());
                    assertThat(CodeRefs.parse(v.text())).as("parse").contains(expected);
                    assertThat(CodeRefs.format(expected)).as("format").isEqualTo(v.text());
                    assertThat(expected.anchoring()).as("anchoring").isEqualTo(v.anchoring());
                }));
    }

    @TestFactory
    Stream<DynamicTest> invalidVectorsDoNotParse() {
        return CodeRefVectors.invalid().stream()
                .map(v -> DynamicTest.dynamicTest(
                        v.name(), () -> assertThat(CodeRefs.parse(v.text())).isEmpty()));
    }

    @TestFactory
    Stream<DynamicTest> unbuildableVectorsAreRefused() {
        return CodeRefVectors.unbuildable().stream()
                .map(v -> DynamicTest.dynamicTest(
                        v.name(),
                        () -> assertThatThrownBy(() -> CodeRefVectors.build(v.ref()))
                                .isInstanceOf(IllegalArgumentException.class)));
    }

    @Test
    void theVectorsCoverTheHostileCasesTheBriefNames() {
        List<String> names = new ArrayList<>();
        CodeRefVectors.invalid().forEach(v -> names.add(v.name()));
        assertThat(names)
                .contains(
                        "a .. segment",
                        "an encoded NUL",
                        "an encoded right-to-left override (U+202E) in a path",
                        "an overlong . (C0 AE)",
                        "a text form of 4,097 characters",
                        "a raw # in a path",
                        "a raw ? in a path",
                        "a raw & in a path");
        assertThat(CodeRefVectors.valid()).hasSizeGreaterThanOrEqualTo(20);
        assertThat(CodeRefVectors.invalid()).hasSizeGreaterThanOrEqualTo(100);
    }

    @Test
    void theTextFormHoldsOnlyUrlSafeCharacters() {
        for (CodeRefVectors.Valid v : CodeRefVectors.valid()) {
            assertThat(v.text()).as(v.name()).matches("[A-Za-z0-9\\-._~%:/$(),\\[\\]]+");
        }
    }

    @Test
    void readsNoMoreThanTheBoundBeforeRefusing() {
        // A long input is refused by its length alone, whatever follows the bound
        String justOver = PREFIX + "a".repeat(CodeRef.TEXT_MAX - PREFIX.length() + 1);
        assertThat(CodeRefs.parse(justOver)).isEmpty();
        String atBound = PREFIX + "a".repeat(1000);
        assertThat(CodeRefs.parse(atBound)).isPresent();
    }

    @Test
    void formatIsTheCanonicalSpellingOfEveryRefThatParses() {
        // Mutations of valid texts: whatever still parses must format back to the same string
        Random random = new Random(20261211);
        String alphabet = "aZ09-._~%:/$(),[]#?& LSCh2F%E%e‮\u0000";
        int parsed = 0;
        for (CodeRefVectors.Valid v : CodeRefVectors.valid()) {
            for (int n = 0; n < 300; n++) {
                StringBuilder s = new StringBuilder(v.text());
                int edits = 1 + random.nextInt(3);
                for (int e = 0; e < edits && !s.isEmpty(); e++) {
                    int at = random.nextInt(s.length());
                    switch (random.nextInt(3)) {
                        case 0 -> s.deleteCharAt(at);
                        case 1 -> s.insert(at, alphabet.charAt(random.nextInt(alphabet.length())));
                        default -> s.setCharAt(at, alphabet.charAt(random.nextInt(alphabet.length())));
                    }
                }
                String text = s.toString();
                Optional<CodeRef> ref = CodeRefs.parse(text);
                if (ref.isPresent()) {
                    parsed++;
                    assertThat(CodeRefs.format(ref.get())).as(text).isEqualTo(text);
                }
            }
        }
        assertThat(parsed).as("some mutations still parse").isPositive();
    }

    @Test
    void everyRefRoundTrips() {
        Random random = new Random(42);
        String pathChars = "ab/._-~ #?&%:+$()[],\\日é😀";
        String symbolChars = "ab.#$(),[]?/:%&日";
        for (int n = 0; n < 2_000; n++) {
            Optional<RepoPath> path =
                    random.nextBoolean() ? Optional.of(randomPath(random, pathChars)) : Optional.empty();
            Optional<LineRange> lines = path.isPresent() && random.nextBoolean()
                    ? Optional.of(LineRange.of(1 + n, 1 + n + random.nextInt(5)))
                    : Optional.empty();
            Optional<SymbolId> symbol = path.isEmpty() || random.nextBoolean()
                    ? Optional.of(SymbolId.of(randomText(random, symbolChars)))
                    : Optional.empty();
            Optional<SymbolId> callee = symbol.isPresent() && random.nextBoolean()
                    ? Optional.of(SymbolId.of(randomText(random, symbolChars)))
                    : Optional.empty();
            Side side = random.nextBoolean() ? Side.HEAD : Side.BASE;
            CodeRef ref = new CodeRef(SHA, side, path, lines, symbol, callee);
            String text = CodeRefs.format(ref);
            assertThat(CodeRefs.parse(text)).as(text).contains(ref);
            assertThat(ref).hasToString(text);
        }
    }

    @Test
    void sidesAreSpeltHAndB() {
        RepoPath p = RepoPath.of("a.txt");
        assertThat(CodeRefs.format(CodeRef.file(SHA, Side.HEAD, p))).isEqualTo(PREFIX + "a.txt");
        assertThat(CodeRefs.format(CodeRef.file(SHA, Side.BASE, p))).isEqualTo("skeptic:" + SHA.hex() + ":b:a.txt");
    }

    @Test
    void theUpperLineBoundsAreInclusive() {
        assertThat(CodeRefs.parse(PREFIX + "a.txt:L10000000")).isPresent();
        assertThat(CodeRefs.parse(PREFIX + "a.txt:L1-5000")).isPresent();
        assertThat(CodeRefs.parse(PREFIX + "a.txt:L1-5001")).isEmpty();
    }

    private static RepoPath randomPath(Random random, String chars) {
        int segments = 1 + random.nextInt(3);
        List<String> parts = new ArrayList<>();
        for (int i = 0; i < segments; i++) {
            String segment;
            do {
                segment = randomText(random, chars.replace("/", ""));
            } while (segment.equals(".") || segment.equals(".."));
            parts.add(segment);
        }
        return RepoPath.of(String.join("/", parts));
    }

    private static String randomText(Random random, String chars) {
        int[] cps = chars.codePoints().toArray();
        StringBuilder s = new StringBuilder();
        int length = 1 + random.nextInt(12);
        for (int i = 0; i < length; i++) {
            s.appendCodePoint(cps[random.nextInt(cps.length)]);
        }
        return s.toString();
    }
}
