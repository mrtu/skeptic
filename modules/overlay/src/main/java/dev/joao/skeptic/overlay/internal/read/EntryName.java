package dev.joao.skeptic.overlay.internal.read;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * An {@code index.json} entry's {@code name} split for the join (overlay format §1.4): {@code [ns.]Outer.Inner.member}
 * by simple names, with an optional lower-case namespace prefix ({@code svc.}, {@code mdl.}) that partial merges add.
 * No package and no parameters. The {@code kind} says whether the last segment is a member.
 *
 * @param types the enclosing types from outermost to innermost, by simple name
 * @param member the member name, {@code <init>} for a constructor, empty for a type
 */
public record EntryName(List<String> types, String member) {
    /** Kinds whose name is a type. */
    private static final Set<String> TYPE_KINDS = Set.of("class", "interface", "enum", "record", "annotation");

    /** Kinds whose name ends in a member of a type. */
    private static final Set<String> MEMBER_KINDS =
            Set.of("method", "constructor", "field", "variable", "constant", "property");

    private static final Pattern PREFIX = Pattern.compile("[a-z][a-z0-9]*");
    private static final Pattern SEGMENT = Pattern.compile("[\\p{L}_$][\\p{L}\\p{N}_$]*");

    public EntryName {
        types = List.copyOf(types);
    }

    /**
     * The name split, or empty for one the join can't use: a kind that is neither a Java type nor a member (a
     * function, component, module or hook), a member with no type before it, or a segment that is not a Java name.
     */
    public static Optional<EntryName> parse(String name, String kind) {
        boolean isType = TYPE_KINDS.contains(kind);
        if ((!isType && !MEMBER_KINDS.contains(kind)) || name.length() > Text.MAX_NAME_CHARS) {
            return Optional.empty();
        }
        List<String> segments = Arrays.asList(name.split("\\.", -1));
        if (segments.size() > 1 && PREFIX.matcher(segments.getFirst()).matches()) {
            segments = segments.subList(1, segments.size());
        }
        if (!segments.stream().allMatch(s -> SEGMENT.matcher(s).matches())) {
            return Optional.empty();
        }
        if (isType) {
            return Optional.of(new EntryName(segments, ""));
        }
        if (segments.size() < 2) {
            return Optional.empty();
        }
        List<String> types = segments.subList(0, segments.size() - 1);
        String member = kind.equals("constructor") ? "<init>" : segments.getLast();
        return Optional.of(new EntryName(types, member));
    }

    /**
     * The key entries are looked up by: the innermost type's simple name, and {@code #member} for a member. A symbol
     * gives the same key through {@link OverlaySymbolName#simpleKey()}.
     */
    public String key() {
        return member.isEmpty() ? types.getLast() : types.getLast() + "#" + member;
    }

    public boolean isType() {
        return member.isEmpty();
    }

    /**
     * Whether the symbol is this entry's: the same member, and the entry's types the innermost of the symbol's type,
     * segment by segment, so {@code Inner.run} and {@code Outer.Inner.run} both name {@code a.b.Outer$Inner#run(int)}.
     */
    public boolean names(OverlaySymbolName symbol) {
        if (!symbol.member().equals(member)) {
            return false;
        }
        List<String> asked = Arrays.asList(symbol.type().split("\\.", -1));
        if (asked.size() < types.size()) {
            return false;
        }
        return asked.subList(asked.size() - types.size(), asked.size()).equals(types);
    }
}
