package dev.joao.skeptic.spike.s6;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Cross-checks GraphQL root fields found in Java against schema files.
 */
public class GraphQLSchemaCrossCheck {

    private final Path sourceRoot;

    public GraphQLSchemaCrossCheck(Path sourceRoot) {
        this.sourceRoot = sourceRoot;
    }

    private void extractTypeFields(String content, String typeName, Set<String> fields, Pattern fieldPattern) {
        // Find "type TypeName {" or "extend type TypeName {" and extract fields until matching "}"
        Pattern typePattern = Pattern.compile("(?:extend\\s+)?type\\s+" + Pattern.quote(typeName) + "\\s*\\{");
        Matcher typeMatcher = typePattern.matcher(content);

        while (typeMatcher.find()) {
            int start = typeMatcher.end();
            int braceCount = 1;
            int end = start;

            // Find matching close brace
            while (end < content.length() && braceCount > 0) {
                char c = content.charAt(end);
                if (c == '{') braceCount++;
                else if (c == '}') braceCount--;
                end++;
            }

            if (braceCount == 0) {
                String fieldsBlock = content.substring(start, end - 1);

                // Split into lines and extract field names
                for (String line : fieldsBlock.split("\n")) {
                    line = line.trim();
                    // Skip comments, empty lines, and doc strings
                    if (line.isEmpty() || line.startsWith("#") || line.startsWith("\"\"\"")) {
                        continue;
                    }

                    // Field pattern: fieldName: Type or fieldName(args): Type
                    // But NOT inside parentheses (which would be argument names)
                    // Remove anything inside parentheses first to avoid counting arguments
                    String lineWithoutArgs = line.replaceAll("\\([^)]*\\)", "()");

                    Matcher fieldMatcher = fieldPattern.matcher(lineWithoutArgs);
                    if (fieldMatcher.find()) {
                        String fieldName = fieldMatcher.group(1);
                        // Filter out directive names and schema keywords
                        if (!fieldName.equals("extend") && !fieldName.equals("schema") &&
                            !fieldName.equals("directive") && !fieldName.equals("scalar")) {
                            fields.add(fieldName);
                        }
                    }
                }
            }
        }
    }

    public void crossCheck(List<EntryPointExtractor.EntryPoint> rootFields) throws IOException {
        System.out.println("\n=== GraphQL Schema Cross-Check ===\n");

        // Find all .graphqls files
        List<Path> schemaFiles = new ArrayList<>();
        try (Stream<Path> paths = Files.walk(sourceRoot)) {
            paths.filter(p -> p.toString().endsWith(".graphqls") || p.toString().endsWith(".graphql"))
                .forEach(schemaFiles::add);
        }

        System.out.println("Found " + schemaFiles.size() + " GraphQL schema files");

        // Extract Query and Mutation fields from schemas
        Set<String> schemaQueryFields = new HashSet<>();
        Set<String> schemaMutationFields = new HashSet<>();

        // More precise pattern that handles braces properly
        Pattern fieldPattern = Pattern.compile("^\\s*(\\w+)\\s*[:(]", Pattern.MULTILINE);

        for (Path schemaFile : schemaFiles) {
            String content = Files.readString(schemaFile);

            // Extract Query fields - handle nested braces properly
            extractTypeFields(content, "Query", schemaQueryFields, fieldPattern);
            extractTypeFields(content, "Mutation", schemaMutationFields, fieldPattern);
        }

        System.out.println("Schema Query fields: " + schemaQueryFields.size());
        System.out.println("Schema Mutation fields: " + schemaMutationFields.size());
        int totalSchemaFields = schemaQueryFields.size() + schemaMutationFields.size();

        // Extract field names from Java entry points
        Set<String> javaFields = new HashSet<>();
        for (EntryPointExtractor.EntryPoint ep : rootFields) {
            // Extract field name from display like "Query.fieldName (in ClassName)" or "Mutation.fieldName (in ClassName)"
            String fieldName = ep.display;
            if (fieldName.contains(".")) {
                // Remove "Query." or "Mutation." prefix
                fieldName = fieldName.substring(fieldName.indexOf('.') + 1);
            }
            if (fieldName.contains(" (")) {
                fieldName = fieldName.substring(0, fieldName.indexOf(" ("));
            }
            javaFields.add(fieldName);
        }

        System.out.println("Java dataFetcher calls: " + javaFields.size());

        // Calculate match rate
        Set<String> allSchemaFields = new HashSet<>();
        allSchemaFields.addAll(schemaQueryFields);
        allSchemaFields.addAll(schemaMutationFields);

        Set<String> matched = new HashSet<>(allSchemaFields);
        matched.retainAll(javaFields);

        Set<String> inSchemaNotInJava = new HashSet<>(allSchemaFields);
        inSchemaNotInJava.removeAll(javaFields);

        Set<String> inJavaNotInSchema = new HashSet<>(javaFields);
        inJavaNotInSchema.removeAll(allSchemaFields);

        double matchRate = totalSchemaFields > 0 ? (double) matched.size() / totalSchemaFields : 0.0;

        System.out.println("\nMatched: " + matched.size() + " / " + totalSchemaFields);
        System.out.println("Match rate: " + String.format("%.1f%%", matchRate * 100));

        if (!inSchemaNotInJava.isEmpty()) {
            System.out.println("\nIn schema but not in Java (" + inSchemaNotInJava.size() + "):");
            inSchemaNotInJava.stream().sorted().limit(20).forEach(f -> System.out.println("  - " + f));
            if (inSchemaNotInJava.size() > 20) {
                System.out.println("  ... and " + (inSchemaNotInJava.size() - 20) + " more");
            }
        }

        if (!inJavaNotInSchema.isEmpty()) {
            System.out.println("\nIn Java but not in schema (" + inJavaNotInSchema.size() + "):");
            inJavaNotInSchema.stream().sorted().limit(20).forEach(f -> System.out.println("  - " + f));
            if (inJavaNotInSchema.size() > 20) {
                System.out.println("  ... and " + (inJavaNotInSchema.size() - 20) + " more");
            }
        }

        // Pass/fail assessment
        boolean pass = matchRate >= 0.95;
        System.out.println("\nSchema match criterion (≥95%): " + (pass ? "PASS" : "FAIL"));
    }
}
