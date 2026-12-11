package dev.joao.skeptic.analyse.internal.signals;

import dev.joao.skeptic.analyse.signals.SignalContext;
import dev.joao.skeptic.core.git.FileDiff;
import dev.joao.skeptic.core.model.CommitSha;
import dev.joao.skeptic.core.model.RepoPath;
import graphql.language.AstPrinter;
import graphql.language.Definition;
import graphql.language.Document;
import graphql.language.FieldDefinition;
import graphql.language.InputObjectTypeDefinition;
import graphql.language.InputValueDefinition;
import graphql.language.InterfaceTypeDefinition;
import graphql.language.ObjectTypeDefinition;
import graphql.language.SourceLocation;
import graphql.parser.Parser;
import graphql.parser.ParserEnvironment;
import graphql.parser.ParserOptions;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The fields the changed GraphQL schema files declare at one side: object, interface and input types and their
 * extensions, keyed {@code Type.field}. Files are parsed with graphql-java's document parser, within limits, so an
 * unparseable or oversized file is a note, never an error.
 */
final class SchemaFields {
    private static final ParserOptions OPTIONS = ParserOptions.newParserOptions()
            .captureSourceLocation(true)
            .captureLineComments(false)
            .captureIgnoredChars(false)
            .maxCharacters((int) Sources.MAX_FILE_BYTES)
            .maxTokens(2_000_000)
            .maxWhitespaceTokens(2_000_000)
            .maxRuleDepth(500)
            .build();

    /**
     * A field's shape at one side.
     *
     * @param type the field's type as written, such as {@code [Experiment!]!}
     * @param arguments by name, in order. Empty for an input field
     * @param path the file declaring it
     * @param line its 1-based line in that file
     */
    record Field(String type, Map<String, Argument> arguments, RepoPath path, int line) {
        Field {
            arguments = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(arguments));
        }
    }

    /**
     * A field argument.
     *
     * @param type its type as written, such as {@code ID!}
     * @param defaulted true when it has a default value
     */
    record Argument(String type, boolean defaulted) {}

    /**
     * The fields of one side.
     *
     * @param fields by {@code Type.field}, in file then declaration order
     * @param complete false when a changed schema file at this side could not be read or parsed
     */
    record Side(Map<String, Field> fields, boolean complete) {}

    private SchemaFields() {}

    /** The fields of the diff's schema files at the merge-base, or at the head. */
    static Side of(SignalContext context, Sources sources, Notes notes, boolean head) {
        CommitSha commit = head ? context.head().commit() : context.base().commit();
        Map<String, Field> fields = new LinkedHashMap<>();
        boolean complete = true;
        for (FileDiff file : context.diff().files()) {
            Optional<RepoPath> path = head ? file.headPath() : file.basePath();
            if (path.isEmpty() || !context.rules().isSchemaFile(path.get())) {
                continue;
            }
            Optional<String> text = sources.read(commit, path.get());
            if (text.isEmpty()) {
                complete = false;
                continue;
            }
            try {
                collect(parse(text.get()), path.get(), fields);
            } catch (RuntimeException e) {
                // graphql-java reports a syntax error or a limit as an unchecked exception
                notes.add("schema not parsed at the " + (head ? "head" : "merge-base") + ": "
                        + Quote.of(path.get().value()));
                complete = false;
            }
        }
        return new Side(fields, complete);
    }

    static Document parse(String text) {
        return new Parser()
                .parseDocument(ParserEnvironment.newParserEnvironment()
                        .document(text)
                        .parserOptions(OPTIONS)
                        .build());
    }

    private static void collect(Document document, RepoPath path, Map<String, Field> out) {
        for (Definition<?> definition : document.getDefinitions()) {
            if (definition instanceof ObjectTypeDefinition type) {
                for (FieldDefinition f : type.getFieldDefinitions()) {
                    out.putIfAbsent(type.getName() + "." + f.getName(), field(f, path));
                }
            } else if (definition instanceof InterfaceTypeDefinition type) {
                for (FieldDefinition f : type.getFieldDefinitions()) {
                    out.putIfAbsent(type.getName() + "." + f.getName(), field(f, path));
                }
            } else if (definition instanceof InputObjectTypeDefinition type) {
                for (InputValueDefinition f : type.getInputValueDefinitions()) {
                    out.putIfAbsent(
                            type.getName() + "." + f.getName(),
                            new Field(AstPrinter.printAst(f.getType()), Map.of(), path, line(f.getSourceLocation())));
                }
            }
        }
    }

    private static Field field(FieldDefinition f, RepoPath path) {
        Map<String, Argument> arguments = new LinkedHashMap<>();
        List<InputValueDefinition> args = f.getInputValueDefinitions();
        for (InputValueDefinition a : args) {
            arguments.put(a.getName(), new Argument(AstPrinter.printAst(a.getType()), a.getDefaultValue() != null));
        }
        return new Field(AstPrinter.printAst(f.getType()), arguments, path, line(f.getSourceLocation()));
    }

    private static int line(@org.jspecify.annotations.Nullable SourceLocation location) {
        return location == null ? 0 : location.getLine();
    }
}
