package dev.joao.skeptic.workflows.internal.analyse;

import com.fasterxml.jackson.annotation.JsonInclude;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.PrNumber;
import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import java.util.function.Function;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.SerializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.ValueSerializer;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.module.SimpleModule;

/**
 * The JSON the analyse job stores: each stage's result and the plan. Ids, paths and SHAs are plain strings and a PR
 * number a plain number, as ANA-2's golden serialiser and the contracts write them, so a stored plan reads the same in
 * SQL as in the API. Absent values are left out, and every record reads back equal to what was written.
 */
public final class AnalyseJson {
    private static final JsonMapper MAPPER = JsonMapper.builder()
            .changeDefaultPropertyInclusion(
                    i -> JsonInclude.Value.construct(JsonInclude.Include.NON_ABSENT, JsonInclude.Include.NON_ABSENT))
            .addModule(values())
            .build();

    private AnalyseJson() {}

    /** The mapper, for callers that build JSON trees. */
    public static JsonMapper mapper() {
        return MAPPER;
    }

    public static String write(Object value) {
        return MAPPER.writeValueAsString(value);
    }

    public static <T> T read(String json, Class<T> type) {
        return MAPPER.readValue(json, type);
    }

    public static <T> T read(String json, TypeReference<T> type) {
        return MAPPER.readValue(json, type);
    }

    private static SimpleModule values() {
        SimpleModule module = new SimpleModule("skeptic-values");
        text(module, SymbolId.class, SymbolId::value, SymbolId::of);
        text(module, RepoPath.class, RepoPath::value, RepoPath::of);
        text(module, CommitSha.class, CommitSha::hex, CommitSha::of);
        module.addSerializer(PrNumber.class, new ValueSerializer<PrNumber>() {
            @Override
            public void serialize(PrNumber value, JsonGenerator gen, SerializationContext context)
                    throws JacksonException {
                gen.writeNumber(value.value());
            }
        });
        module.addDeserializer(PrNumber.class, new ValueDeserializer<PrNumber>() {
            @Override
            public PrNumber deserialize(JsonParser p, DeserializationContext context) throws JacksonException {
                if (p.currentToken() != JsonToken.VALUE_NUMBER_INT) {
                    return (PrNumber) context.handleUnexpectedToken(PrNumber.class, p);
                }
                return PrNumber.of(p.getIntValue());
            }
        });
        return module;
    }

    private static <T> void text(
            SimpleModule module, Class<T> type, Function<T, String> write, Function<String, T> read) {
        module.addSerializer(type, new ValueSerializer<T>() {
            @Override
            public void serialize(T value, JsonGenerator gen, SerializationContext context) throws JacksonException {
                gen.writeString(write.apply(value));
            }
        });
        module.addDeserializer(type, new ValueDeserializer<T>() {
            @Override
            public T deserialize(JsonParser p, DeserializationContext context) throws JacksonException {
                if (p.currentToken() != JsonToken.VALUE_STRING) {
                    return type.cast(context.handleUnexpectedToken(type, p));
                }
                return read.apply(p.getString());
            }
        });
    }
}
