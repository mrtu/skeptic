package dev.joao.skeptic.analyse.internal.changes;

import java.util.BitSet;

/**
 * Which lines of a Java file hold code: not blank, and not wholly inside comments. One pass over the file, so a line
 * inside a block comment that opened lines earlier, such as a licence header, holds none. String, character and text
 * block literals are code, and a comment opener inside one opens nothing.
 */
final class CodeLines {
    private CodeLines() {}

    /** Bit {@code n} is set when line {@code n} (1-based) holds code. */
    static BitSet of(String[] lines) {
        BitSet code = new BitSet(lines.length + 1);
        boolean comment = false;
        boolean textBlock = false;
        for (int n = 0; n < lines.length; n++) {
            String line = lines[n];
            if (textBlock) {
                code.set(n + 1);
            }
            int i = 0;
            while (i < line.length()) {
                if (comment) {
                    int end = line.indexOf("*/", i);
                    comment = end < 0;
                    i = end < 0 ? line.length() : end + 2;
                } else if (textBlock) {
                    int end = textBlockEnd(line, i);
                    textBlock = end < 0;
                    i = end < 0 ? line.length() : end;
                } else if (line.startsWith("//", i)) {
                    i = line.length();
                } else if (line.startsWith("/*", i)) {
                    comment = true;
                    i += 2;
                } else if (line.startsWith("\"\"\"", i)) {
                    code.set(n + 1);
                    textBlock = true;
                    i += 3;
                } else {
                    char c = line.charAt(i);
                    if (!Character.isWhitespace(c)) {
                        code.set(n + 1);
                    }
                    i = c == '"' || c == '\'' ? literalEnd(line, i) : i + 1;
                }
            }
        }
        return code;
    }

    /** The index after the {@code """} closing a text block, searching from {@code from}, or -1. */
    private static int textBlockEnd(String line, int from) {
        int i = from;
        while (i < line.length()) {
            if (line.charAt(i) == '\\') {
                i += 2;
            } else if (line.startsWith("\"\"\"", i)) {
                return i + 3;
            } else {
                i++;
            }
        }
        return -1;
    }

    /** The index after the string or character literal opening at {@code start}, or the line's end. */
    private static int literalEnd(String line, int start) {
        char quote = line.charAt(start);
        int i = start + 1;
        while (i < line.length()) {
            char c = line.charAt(i);
            if (c == '\\') {
                i += 2;
            } else if (c == quote) {
                return i + 1;
            } else {
                i++;
            }
        }
        return line.length();
    }
}
