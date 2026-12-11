package dev.joao.skeptic.analyse.internal.signals;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The keys of a configuration file with the line each is first set on: Java properties, YAML (dotted paths from the
 * indentation) and HOCON (dotted paths from the braces). A lenient line scan, not a parser: it never fails, and what
 * it can't read it skips.
 */
final class ConfigKeys {
    /** Lines longer than this are skipped: no real key line is. */
    private static final int MAX_LINE = 4096;

    private static final Pattern YAML_KEY =
            Pattern.compile("([^\\s#:'\"{}\\[\\],&*!|>%@`-][^:#]*?|\"[^\"]*\"|'[^']*')\\s*:(\\s|$)");
    private static final Pattern HOCON_KEY = Pattern.compile("([A-Za-z0-9_.\\-]+|\"[^\"]*\")\\s*(\\{|=|:|\\+=)");

    private ConfigKeys() {}

    /** The keys of a file, read by its extension: {@code yml}, {@code yaml}, {@code conf} or else properties. */
    static Map<String, Integer> of(String fileName, String text) {
        String lower = fileName.toLowerCase(java.util.Locale.ROOT);
        if (lower.endsWith(".yml") || lower.endsWith(".yaml")) {
            return yaml(text);
        }
        if (lower.endsWith(".conf")) {
            return hocon(text);
        }
        return properties(text);
    }

    static Map<String, Integer> properties(String text) {
        Map<String, Integer> keys = new LinkedHashMap<>();
        String[] lines = text.split("\n", -1);
        boolean continued = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            boolean wasContinued = continued;
            continued = endsWithOddBackslashes(line);
            if (wasContinued || line.length() > MAX_LINE) {
                continue;
            }
            String t = line.stripLeading();
            if (t.isEmpty() || t.startsWith("#") || t.startsWith("!")) {
                continue;
            }
            int end = 0;
            while (end < t.length()) {
                char c = t.charAt(end);
                if (c == '\\') {
                    end += 2;
                    continue;
                }
                if (c == '=' || c == ':' || Character.isWhitespace(c)) {
                    break;
                }
                end++;
            }
            String key = t.substring(0, Math.min(end, t.length()));
            if (!key.isEmpty()) {
                keys.putIfAbsent(key, i + 1);
            }
        }
        return keys;
    }

    private static boolean endsWithOddBackslashes(String line) {
        String s = line.stripTrailing();
        int count = 0;
        for (int i = s.length() - 1; i >= 0 && s.charAt(i) == '\\'; i--) {
            count++;
        }
        return count % 2 == 1;
    }

    static Map<String, Integer> yaml(String text) {
        Map<String, Integer> keys = new LinkedHashMap<>();
        Deque<Map.Entry<Integer, String>> stack = new ArrayDeque<>();
        String[] lines = text.split("\n", -1);
        int blockIndent = -1;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.length() > MAX_LINE) {
                continue;
            }
            String t = line.strip();
            int indent = line.length() - line.stripLeading().length();
            if (blockIndent >= 0) {
                if (t.isEmpty() || indent > blockIndent) {
                    continue;
                }
                blockIndent = -1;
            }
            if (t.isEmpty() || t.startsWith("#")) {
                continue;
            }
            if (t.equals("---") || t.startsWith("--- ")) {
                stack.clear();
                continue;
            }
            String body = t;
            int keyIndent = indent;
            while (body.startsWith("- ") || body.equals("-")) {
                // A list item: its keys sit one level under the list's key
                body = body.substring(1).stripLeading();
                keyIndent = line.indexOf(body.isEmpty() ? "-" : body);
            }
            while (!stack.isEmpty() && stack.peek().getKey() >= keyIndent) {
                stack.pop();
            }
            Matcher m = YAML_KEY.matcher(body);
            if (!m.lookingAt()) {
                continue;
            }
            String key = unquote(m.group(1).strip());
            String path = path(stack, key);
            keys.putIfAbsent(path, i + 1);
            String value = body.substring(m.end()).strip();
            if (value.startsWith("|") || value.startsWith(">")) {
                blockIndent = keyIndent;
            }
            if (value.isEmpty() || value.startsWith("#") || value.startsWith("|") || value.startsWith(">")) {
                stack.push(Map.entry(keyIndent, key));
            }
        }
        return keys;
    }

    static Map<String, Integer> hocon(String text) {
        Map<String, Integer> keys = new LinkedHashMap<>();
        Deque<Map.Entry<Integer, String>> stack = new ArrayDeque<>();
        String[] lines = text.split("\n", -1);
        int depth = 0;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line.length() > MAX_LINE) {
                continue;
            }
            String t = line.strip();
            if (t.isEmpty() || t.startsWith("#") || t.startsWith("//")) {
                continue;
            }
            while (t.startsWith("}")) {
                depth = Math.max(0, depth - 1);
                while (!stack.isEmpty() && stack.peek().getKey() >= depth) {
                    stack.pop();
                }
                t = t.substring(1).strip();
            }
            Matcher m = HOCON_KEY.matcher(t);
            if (!m.lookingAt()) {
                continue;
            }
            String key = unquote(m.group(1));
            String path = path(stack, key);
            keys.putIfAbsent(path, i + 1);
            String rest = t.substring(m.end(1)).strip();
            boolean opens = rest.startsWith("{") || rest.matches("[=:]\\s*\\{.*");
            if (opens && !rest.contains("}")) {
                stack.push(Map.entry(depth, key));
                depth++;
            }
        }
        return keys;
    }

    private static String path(Deque<Map.Entry<Integer, String>> stack, String key) {
        StringBuilder out = new StringBuilder();
        var it = stack.descendingIterator();
        while (it.hasNext()) {
            out.append(it.next().getValue()).append('.');
        }
        return out.append(key).toString();
    }

    private static String unquote(String key) {
        if (key.length() >= 2
                && ((key.startsWith("\"") && key.endsWith("\"")) || (key.startsWith("'") && key.endsWith("'")))) {
            return key.substring(1, key.length() - 1);
        }
        return key;
    }
}
