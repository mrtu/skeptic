package dev.joao.skeptic.index.internal.entry;

import dev.joao.skeptic.core.model.RepoPath;
import dev.joao.skeptic.core.model.SymbolId;
import dev.joao.skeptic.index.entry.EntryPointCheck;
import dev.joao.skeptic.index.entry.EntryPointCheck.CheckedField;
import dev.joao.skeptic.index.entry.EntryPointCheck.Status;
import graphql.language.Definition;
import graphql.language.Document;
import graphql.language.FieldDefinition;
import graphql.language.ObjectTypeDefinition;
import graphql.language.OperationTypeDefinition;
import graphql.language.SDLDefinition;
import graphql.language.SchemaDefinition;
import graphql.language.SourceLocation;
import graphql.parser.Parser;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeDefinitionRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * The GraphQL schema check (DESIGN §9.5): parses a tree's {@code *.graphqls} and {@code *.graphql} files with graphql-java's
 * {@link SchemaParser}, one file at a time, and matches each root field ({@code Query} and {@code Mutation}, or the
 * types a {@code schema {}} block or its extension names, {@code extend type} included) to the fetchers recorded
 * under that type.
 *
 * <p>The input is capped: at most {@value #MAX_FILES} files, {@value #MAX_FILE_BYTES} bytes each and
 * {@value #MAX_TOTAL_BYTES} in all. A file over a cap, one that can't be read and one that doesn't parse are notes and
 * left out. The check never fails a run.
 */
public final class SchemaCheck {

    public static final int MAX_FILES = 2_000;
    public static final long MAX_FILE_BYTES = 1L << 20;
    public static final long MAX_TOTAL_BYTES = 32L << 20;

    /** Schema file extensions, both in use. */
    public static final List<String> EXTENSIONS = List.of(".graphqls", ".graphql");

    /** A fetcher recorded under a type, where it was registered. */
    public record Registration(String type, String field, SymbolId resolver, RepoPath path, int line) {}

    /**
     * What the check found: absent when the tree has no schema file that parsed, with the notes either way.
     */
    public record Outcome(Optional<EntryPointCheck> check, List<String> notes) {
        public Outcome {
            notes = List.copyOf(notes);
        }
    }

    private SchemaCheck() {}

    /** Checks the schema files under {@code root} against {@code registrations}. Never throws for the tree. */
    public static Outcome check(Path root, List<Registration> registrations) {
        return check(root, registrations, MAX_FILES, MAX_FILE_BYTES, MAX_TOTAL_BYTES);
    }

    static Outcome check(
            Path root, List<Registration> registrations, int maxFiles, long maxFileBytes, long maxTotalBytes) {
        List<String> notes = new ArrayList<>();
        List<Path> files = schemaFiles(root, notes);
        if (files.size() > maxFiles) {
            notes.add("Schema check: " + files.size() + " schema files, only the first " + maxFiles + " read.");
            files = files.subList(0, maxFiles);
        }
        Map<RepoPath, TypeDefinitionRegistry> parsed = new LinkedHashMap<>();
        long total = 0;
        for (Path file : files) {
            RepoPath path = RepoPath.of(root.relativize(file).toString().replace('\\', '/'));
            try {
                long size = Files.size(file);
                if (size > maxFileBytes) {
                    notes.add("Schema check: " + path.value() + " is over " + maxFileBytes + " bytes, left out.");
                    continue;
                }
                if (total + size > maxTotalBytes) {
                    notes.add("Schema check: schema files over " + maxTotalBytes + " bytes in all, " + path.value()
                            + " and later files left out.");
                    break;
                }
                total += size;
                Document document = Parser.parse(Files.readString(file, StandardCharsets.UTF_8));
                int all = document.getDefinitions().size();
                Document schema = schemaOnly(document);
                int kept = schema.getDefinitions().size();
                if (kept == 0 && all > 0) {
                    // Queries and fragments, such as a test's operations: not a schema
                    continue;
                }
                if (kept < all) {
                    notes.add("Schema check: " + path.value() + " mixes operations with schema definitions, only"
                            + " the schema definitions read.");
                }
                parsed.put(path, new SchemaParser().buildRegistry(schema));
            } catch (IOException | RuntimeException | StackOverflowError e) {
                notes.add("Schema check: " + path.value() + " does not parse, left out: " + firstLine(e) + ".");
            }
        }
        if (parsed.isEmpty()) {
            return new Outcome(Optional.empty(), notes);
        }
        return new Outcome(Optional.of(match(parsed, registrations)), notes);
    }

    private static EntryPointCheck match(
            Map<RepoPath, TypeDefinitionRegistry> parsed, List<Registration> registrations) {
        Set<String> roots = rootTypes(parsed.values());
        Map<String, Location> schemaFields = new LinkedHashMap<>();
        parsed.forEach((path, registry) -> {
            for (String root : roots) {
                List<ObjectTypeDefinition> definitions = new ArrayList<>();
                if (registry.getTypeOrNull(root) instanceof ObjectTypeDefinition definition) {
                    definitions.add(definition);
                }
                definitions.addAll(registry.objectTypeExtensions().getOrDefault(root, List.of()));
                for (ObjectTypeDefinition definition : definitions) {
                    for (FieldDefinition field : definition.getFieldDefinitions()) {
                        schemaFields.putIfAbsent(
                                root + "." + field.getName(), new Location(path, line(field.getSourceLocation())));
                    }
                }
            }
        });
        Map<String, List<Registration>> byField = new LinkedHashMap<>();
        for (Registration registration : registrations) {
            if (roots.contains(registration.type())) {
                byField.computeIfAbsent(registration.type() + "." + registration.field(), k -> new ArrayList<>())
                        .add(registration);
            }
        }
        List<CheckedField> fields = new ArrayList<>();
        schemaFields.forEach((key, location) -> {
            int dot = key.indexOf('.');
            List<Registration> resolvers = byField.getOrDefault(key, List.of());
            fields.add(new CheckedField(
                    resolvers.isEmpty() ? Status.NO_RESOLVER : Status.MATCHED,
                    key.substring(0, dot),
                    key.substring(dot + 1),
                    location.path(),
                    location.line(),
                    resolvers.stream().findFirst().map(Registration::resolver)));
        });
        byField.forEach((key, resolvers) -> {
            if (!schemaFields.containsKey(key)) {
                for (Registration r : resolvers) {
                    fields.add(new CheckedField(
                            Status.NO_SCHEMA_FIELD,
                            r.type(),
                            r.field(),
                            r.path(),
                            r.line(),
                            Optional.of(r.resolver())));
                }
            }
        });
        return new EntryPointCheck(parsed.size(), fields);
    }

    /** The query and mutation type names: from {@code schema {}} blocks and their extensions, else the defaults. */
    static Set<String> rootTypes(Iterable<TypeDefinitionRegistry> registries) {
        Set<String> query = new LinkedHashSet<>();
        Set<String> mutation = new LinkedHashSet<>();
        for (TypeDefinitionRegistry registry : registries) {
            List<SchemaDefinition> schemas = new ArrayList<>();
            registry.schemaDefinition().ifPresent(schemas::add);
            schemas.addAll(registry.getSchemaExtensionDefinitions());
            for (SchemaDefinition schema : schemas) {
                for (OperationTypeDefinition operation : schema.getOperationTypeDefinitions()) {
                    switch (operation.getName()) {
                        case "query" -> query.add(operation.getTypeName().getName());
                        case "mutation" -> mutation.add(operation.getTypeName().getName());
                        default -> {}
                    }
                }
            }
        }
        Set<String> roots = new LinkedHashSet<>(query.isEmpty() ? Set.of("Query") : query);
        roots.addAll(mutation.isEmpty() ? Set.of("Mutation") : mutation);
        return roots;
    }

    private static List<Path> schemaFiles(Path root, List<String> notes) {
        try (Stream<Path> walk = Files.walk(root)) {
            return walk.filter(p -> isSchemaFile(p.getFileName().toString()))
                    .filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS))
                    .sorted()
                    .toList();
        } catch (IOException | RuntimeException e) {
            notes.add("Schema check: cannot list the schema files: " + firstLine(e) + ".");
            return List.of();
        }
    }

    /** The document without its operations and fragments. graphql-java types its definition lists raw. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static Document schemaOnly(Document document) {
        List<Definition> schema = new ArrayList<>();
        for (Definition definition : document.getDefinitions()) {
            if (definition instanceof SDLDefinition) {
                schema.add(definition);
            }
        }
        return document.transform(builder -> builder.definitions(schema));
    }

    static boolean isSchemaFile(String name) {
        return EXTENSIONS.stream().anyMatch(name::endsWith);
    }

    private static int line(@Nullable SourceLocation location) {
        return location == null ? 1 : Math.max(1, location.getLine());
    }

    private static String firstLine(Throwable e) {
        String message = String.valueOf(e.getMessage()).strip();
        int newline = message.indexOf('\n');
        String first = newline < 0 ? message : message.substring(0, newline);
        return e.getClass().getSimpleName() + ": " + (first.length() > 200 ? first.substring(0, 200) + "..." : first);
    }

    private record Location(RepoPath path, int line) {}
}
