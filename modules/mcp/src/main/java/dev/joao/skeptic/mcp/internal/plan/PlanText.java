package dev.joao.skeptic.mcp.internal.plan;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.function.Function;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;

/** Untrusted text made safe to hand on as data, and the mapper that writes plan records as the contract does. */
final class PlanText {
    /** Writes ids, paths and SHAs as plain strings and leaves absent values out. */
    static final JsonMapper MAPPER = JsonMapper.builder()
            .changeDefaultPropertyInclusion(
                    i -> JsonInclude.Value.construct(JsonInclude.Include.NON_ABSENT, JsonInclude.Include.NON_ABSENT))
            .addModule(values())
            .build();

    private static final String ELLIPSIS = "…";

    private PlanText() {}

    /**
     * The text with control characters (but tab and newline), line and paragraph separators, format characters (bidi
     * controls, zero-width marks, tags), lone surrogates, private use and unassigned code points removed, cut to
     * {@code max} code points with an ellipsis.
     */
    static String clean(String raw, int max) {
        StringBuilder out = new StringBuilder(Math.min(raw.length(), max + 1));
        int kept = 0;
        for (int i = 0; i < raw.length(); ) {
            int cp = raw.codePointAt(i);
            i += Character.charCount(cp);
            if (!allowed(cp)) {
                continue;
            }
            if (kept == max) {
                out.append(ELLIPSIS);
                break;
            }
            out.appendCodePoint(cp);
            kept++;
        }
        return out.toString();
    }

    private static boolean allowed(int cp) {
        if (cp == '\n' || cp == '\t') {
            return true;
        }
        return switch (Character.getType(cp)) {
            case Character.CONTROL,
                    Character.FORMAT,
                    Character.LINE_SEPARATOR,
                    Character.PARAGRAPH_SEPARATOR,
                    Character.SURROGATE,
                    Character.PRIVATE_USE,
                    Character.UNASSIGNED -> false;
            default -> true;
        };
    }

    private static SimpleModule values() {
        SimpleModule module = new SimpleModule("skeptic-plan-values");
        text(module, SymbolId.class, SymbolId::value);
        text(module, RepoPath.class, RepoPath::value);
        text(module, CommitSha.class, CommitSha::hex);
        module.addSerializer(PrNumber.class, new ValueSerializer<PrNumber>() {
            @Override
            public void serialize(PrNumber value, JsonGenerator gen, SerializationContext context)
                    throws JacksonException {
                gen.writeNumber(value.value());
            }
        });
        return module;
    }

    private static <T> void text(SimpleModule module, Class<T> type, Function<T, String> write) {
        module.addSerializer(type, new ValueSerializer<T>() {
            @Override
            public void serialize(T value, JsonGenerator gen, SerializationContext context) throws JacksonException {
                gen.writeString(write.apply(value));
            }
        });
    }
}
