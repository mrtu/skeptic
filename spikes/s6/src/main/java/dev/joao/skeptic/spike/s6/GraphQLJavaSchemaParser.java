package dev.joao.skeptic.spike.s6;

import graphql.language.*;
import graphql.parser.Parser;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;

/**
 * Parses GraphQL schema files using graphql-java to extract root fields properly.
 * Counts only Query, Mutation and Subscription FIELDS, never arguments.
 */
public class GraphQLJavaSchemaParser {

    private final Path sourceRoot;
    private final Set<String> queryFields = new LinkedHashSet<>();
    private final Set<String> mutationFields = new LinkedHashSet<>();
    private final Set<String> subscriptionFields = new LinkedHashSet<>();

    public GraphQLJavaSchemaParser(Path sourceRoot) {
        this.sourceRoot = sourceRoot;
    }

    public void parse() throws IOException {
        // Find all .graphqls and .graphql files
        List<Path> schemaFiles = new ArrayList<>();
        try (Stream<Path> paths = Files.walk(sourceRoot)) {
            paths.filter(p -> {
                String path = p.toString();
                return path.endsWith(".graphqls") || path.endsWith(".graphql");
            }).forEach(schemaFiles::add);
        }

        System.out.println("Found " + schemaFiles.size() + " GraphQL schema files");

        Parser parser = new Parser();

        for (Path schemaFile : schemaFiles) {
            try {
                String content = Files.readString(schemaFile);
                Document document = parser.parseDocument(content);

                // Visit all definitions
                for (Definition<?> definition : document.getDefinitions()) {
                    if (definition instanceof ObjectTypeDefinition) {
                        ObjectTypeDefinition objType = (ObjectTypeDefinition) definition;
                        extractFields(objType.getName(), objType.getFieldDefinitions());
                    } else if (definition instanceof ObjectTypeExtensionDefinition) {
                        ObjectTypeExtensionDefinition objExt = (ObjectTypeExtensionDefinition) definition;
                        extractFields(objExt.getName(), objExt.getFieldDefinitions());
                    }
                }
            } catch (Exception e) {
                System.err.println("Warning: Failed to parse " + schemaFile + ": " + e.getMessage());
            }
        }
    }

    private void extractFields(String typeName, List<FieldDefinition> fieldDefinitions) {
        Set<String> targetSet = null;

        switch (typeName) {
            case "Query":
                targetSet = queryFields;
                break;
            case "Mutation":
                targetSet = mutationFields;
                break;
            case "Subscription":
                targetSet = subscriptionFields;
                break;
            default:
                // Not a root type, ignore
                return;
        }

        for (FieldDefinition field : fieldDefinitions) {
            targetSet.add(field.getName());
        }
    }

    public Set<String> getQueryFields() {
        return queryFields;
    }

    public Set<String> getMutationFields() {
        return mutationFields;
    }

    public Set<String> getSubscriptionFields() {
        return subscriptionFields;
    }

    public int getTotalRootFields() {
        return queryFields.size() + mutationFields.size() + subscriptionFields.size();
    }

    public Set<String> getAllRootFields() {
        Set<String> all = new LinkedHashSet<>();
        all.addAll(queryFields);
        all.addAll(mutationFields);
        all.addAll(subscriptionFields);
        return all;
    }
}
