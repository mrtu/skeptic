package dev.joao.skeptic.analyse.internal.changes;

import dev.joao.skeptic.core.model.RepoPath;
import java.util.regex.Pattern;

/**
 * A path glob of the layer rules. A glob with a {@code /} matches the whole path, and one without matches the file
 * name in any directory. {@code **}{@code /} matches zero or more directories, {@code **} anything, {@code *} and
 * {@code ?} stay within one segment, and {@code [...]} is a character class.
 */
public final class Glob {
    private final String glob;
    private final Pattern pattern;
    private final boolean fileNameOnly;

    private Glob(String glob) {
        if (glob.isBlank() || glob.startsWith("/")) {
            throw new IllegalArgumentException("bad glob: '" + glob + "'");
        }
        this.glob = glob;
        this.fileNameOnly = glob.indexOf('/') < 0 && !glob.contains("**");
        this.pattern = Pattern.compile(toRegex(glob));
    }

    public static Glob of(String glob) {
        return new Glob(glob);
    }

    public boolean matches(RepoPath path) {
        return pattern.matcher(fileNameOnly ? path.fileName() : path.value()).matches();
    }

    private static String toRegex(String glob) {
        StringBuilder re = new StringBuilder();
        int i = 0;
        while (i < glob.length()) {
            char c = glob.charAt(i);
            if (glob.startsWith("**/", i)) {
                re.append("(?:.*/)?");
                i += 3;
            } else if (glob.startsWith("**", i)) {
                re.append(".*");
                i += 2;
            } else if (c == '*') {
                re.append("[^/]*");
                i++;
            } else if (c == '?') {
                re.append("[^/]");
                i++;
            } else if (c == '[') {
                int close = glob.indexOf(']', i + 2);
                if (close < 0) {
                    throw new IllegalArgumentException("unclosed class in glob: " + glob);
                }
                String body = glob.substring(i + 1, close);
                if (!body.matches("[A-Za-z0-9_.-]+")) {
                    throw new IllegalArgumentException("unsupported class in glob: " + glob);
                }
                re.append('[').append(body).append(']');
                i = close + 1;
            } else {
                re.append(Pattern.quote(String.valueOf(c)));
                i++;
            }
        }
        return re.toString();
    }

    @Override
    public String toString() {
        return glob;
    }
}
