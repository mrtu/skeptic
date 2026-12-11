package dev.joao.skeptic.overlay.internal.propose;

import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.overlay.internal.apply.CliArgs;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * Reads the fields of an untrusted proposal payload, adding a problem the agent can act on for each one that is
 * missing, of the wrong type, too long, or unsafe as a command argument. Every text is one line: a line break, a
 * control or an invisible format character is refused, never cleaned, so what the user approves is what is written.
 */
final class Fields {
    private static final int QUOTE_CHARS = 80;

    private final List<String> problems;

    Fields(List<String> problems) {
        this.problems = problems;
    }

    /** Adds a problem for every key the object holds beyond {@code allowed}. */
    void onlyKeys(JsonNode object, String label, Set<String> allowed) {
        for (String key : object.propertyNames()) {
            if (!allowed.contains(key)) {
                problems.add(label + " has an unknown field " + quote(key) + ". Allowed: "
                        + allowed.stream().sorted().toList());
            }
        }
    }

    /**
     * A text field of one line, trimmed, of 1 to {@code max} characters, that may be a command argument. Empty, with a
     * problem when required, when it is absent, and with a problem when it is not a valid text.
     */
    Optional<String> text(JsonNode object, String key, String label, int max, boolean required) {
        JsonNode node = object.path(key);
        if (node.isMissingNode() || node.isNull()) {
            if (required) {
                problems.add(label + " is missing");
            }
            return Optional.empty();
        }
        if (!node.isString()) {
            problems.add(label + " must be a string");
            return Optional.empty();
        }
        String value = node.stringValue().strip();
        if (value.length() > max) {
            problems.add(label + " is " + value.length() + " characters, over the limit of " + max + ". Shorten it");
            return Optional.empty();
        }
        Optional<String> unsafe = CliArgs.problem(value);
        if (unsafe.isPresent()) {
            problems.add(label + " " + quote(value) + " " + unsafe.get() + ". Write it as one plain line");
            return Optional.empty();
        }
        return Optional.of(value);
    }

    /** A repository path, which may be written with a leading {@code /}, that may be a command argument. */
    Optional<RepoPath> path(JsonNode object, String key, String label, int max, boolean required) {
        return text(object, key, label, max, required).flatMap(raw -> path(raw, label));
    }

    /** A repository path from text, with or without a leading {@code /}. */
    Optional<RepoPath> path(String raw, String label) {
        String value = raw.startsWith("/") ? raw.substring(1) : raw;
        try {
            RepoPath path = RepoPath.of(value);
            Optional<String> unsafe = CliArgs.problem(path.value());
            if (unsafe.isPresent()) {
                problems.add(label + " " + quote(raw) + " " + unsafe.get());
                return Optional.empty();
            }
            return Optional.of(path);
        } catch (IllegalArgumentException e) {
            problems.add(label + " " + quote(raw) + " is not a repository path (no '..', '.' or empty segments)");
            return Optional.empty();
        }
    }

    /** A symbol id in DESIGN §9.3 form, {@code fqn} or {@code fqn#member(erasures)}. */
    Optional<SymbolId> symbol(JsonNode object, String key, String label, int max, boolean required) {
        return text(object, key, label, max, required).flatMap(raw -> {
            if (!SymbolIds.wellFormed(raw)) {
                problems.add(label + " " + quote(raw) + " is not a symbol id. Use fqn or fqn#method(paramErasures),"
                        + " e.g. io.x.Foo#bar(java.lang.String,int)");
                return Optional.empty();
            }
            return Optional.of(SymbolId.of(raw));
        });
    }

    /** A line number of at least 1. */
    OptionalInt line(JsonNode object, String key, String label, boolean required) {
        JsonNode node = object.path(key);
        if (node.isMissingNode() || node.isNull()) {
            if (required) {
                problems.add(label + " is missing");
            }
            return OptionalInt.empty();
        }
        if (!node.isIntegralNumber() || !node.canConvertToInt() || node.intValue() < 1) {
            problems.add(label + " must be a line number of at least 1");
            return OptionalInt.empty();
        }
        return OptionalInt.of(node.intValue());
    }

    /** An array of {@code min} to {@code max} items, or empty with a problem. */
    Optional<List<JsonNode>> array(JsonNode object, String key, String label, int min, int max) {
        JsonNode node = object.path(key);
        if (!node.isArray()) {
            problems.add(label + (node.isMissingNode() ? " is missing" : " must be an array"));
            return Optional.empty();
        }
        if (node.size() < min || node.size() > max) {
            problems.add(label + " has " + node.size() + " items. Give " + min + " to " + max);
            return Optional.empty();
        }
        return Optional.of(node.valueStream().toList());
    }

    /** An object, or empty with a problem. */
    Optional<JsonNode> object(JsonNode parent, String key, String label) {
        JsonNode node = parent.path(key);
        if (!node.isObject()) {
            problems.add(label + (node.isMissingNode() ? " is missing" : " must be an object"));
            return Optional.empty();
        }
        return Optional.of(node);
    }

    /** One of the allowed values, or empty with a problem. */
    Optional<String> oneOf(JsonNode object, String key, String label, List<String> allowed, boolean required) {
        return text(object, key, label, 100, required).flatMap(value -> {
            if (!allowed.contains(value)) {
                problems.add(label + " " + quote(value) + " is not one of " + allowed);
                return Optional.empty();
            }
            return Optional.of(value);
        });
    }

    /** Untrusted text quoted for a message, cut so a huge value can't flood it. */
    static String quote(Object value) {
        String text = value.toString();
        StringBuilder out = new StringBuilder("\"");
        for (int i = 0; i < text.length() && i < QUOTE_CHARS; i++) {
            char c = text.charAt(i);
            out.append(Character.isISOControl(c) || Character.getType(c) == Character.FORMAT ? '?' : c);
        }
        if (text.length() > QUOTE_CHARS) {
            out.append('…');
        }
        return out.append('"').toString();
    }
}
