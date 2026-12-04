package dev.joao.skeptic.spike.s6;

import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.dom.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Extracts entry points from netspring Java files using AST parsing and text analysis.
 * Since binding resolution is blocked (see S1), this uses structural patterns.
 */
public class EntryPointExtractor {

    private final Path sourceRoot;

    // Entry point counts by kind
    private final Map<String, List<EntryPoint>> entryPoints = new LinkedHashMap<>();

    // Statistics
    private int totalFiles = 0;
    private int processedFiles = 0;

    public EntryPointExtractor(Path sourceRoot) {
        this.sourceRoot = sourceRoot;
    }

    public void extract() throws IOException {
        System.out.println("Extracting entry points from: " + sourceRoot);

        // Find all Java files
        List<Path> javaFiles = new ArrayList<>();
        try (Stream<Path> paths = Files.walk(sourceRoot)) {
            paths.filter(p -> p.toString().endsWith(".java"))
                .forEach(javaFiles::add);
        }
        totalFiles = javaFiles.size();
        System.out.println("Found " + totalFiles + " Java files");

        // Process each file
        for (Path javaFile : javaFiles) {
            processFile(javaFile);
            processedFiles++;
            if (processedFiles % 200 == 0) {
                System.out.println("  Processed " + processedFiles + " / " + totalFiles + " files...");
            }
        }

        System.out.println("Processing complete");
    }

    private void processFile(Path javaFile) throws IOException {
        String content = Files.readString(javaFile);
        String relativePath = sourceRoot.relativize(javaFile).toString();

        // Parse AST without binding resolution
        ASTParser parser = ASTParser.newParser(AST.JLS21);
        parser.setKind(ASTParser.K_COMPILATION_UNIT);
        parser.setResolveBindings(false);  // Can't use bindings in standalone mode
        parser.setSource(content.toCharArray());
        parser.setUnitName(relativePath);

        Map<String, String> options = JavaCore.getOptions();
        options.put(JavaCore.COMPILER_COMPLIANCE, JavaCore.VERSION_21);
        options.put(JavaCore.COMPILER_SOURCE, JavaCore.VERSION_21);
        parser.setCompilerOptions(options);

        CompilationUnit cu = (CompilationUnit) parser.createAST(null);

        // Extract different entry point kinds
        extractGraphQLWiringConfigurers(cu, relativePath, content);
        extractRestControllers(cu, relativePath);
        extractServletFilters(cu, relativePath);
        extractExceptionHandlers(cu, relativePath);
        extractFlywayMigrations(cu, relativePath);
        extractBackgroundTasks(cu, relativePath, content);
        extractLifecycleCallbacks(cu, relativePath);
        extractMainMethods(cu, relativePath);
        extractTestMethods(cu, relativePath);
    }

    private void extractGraphQLWiringConfigurers(CompilationUnit cu, String file, String content) {
        // Check if file contains GraphQL wiring patterns
        if (content.contains("GraphQLWiringConfigurer") || content.contains("updateWiring")) {
            // Extract class name
            final String[] className = {file.substring(file.lastIndexOf('/') + 1, file.lastIndexOf('.'))};

            cu.accept(new ASTVisitor() {
                @Override
                public boolean visit(TypeDeclaration node) {
                    className[0] = node.getName().getIdentifier();
                    return false;  // We just want the top-level class name
                }
            });

            // Extract dataFetcher calls from the content
            extractDataFetchers(content, file, className[0]);
        }
    }

    private void extractDataFetchers(String content, String file, String className) {
        // Remove comments and normalize whitespace for easier matching
        String normalized = content.replaceAll("//.*", "")
                                  .replaceAll("/\\*.*?\\*/", "")
                                  .replaceAll("\\s+", " ");

        // Pattern: .dataFetcher("fieldName", ...
        // Match across line breaks by using Pattern.DOTALL
        Pattern pattern = Pattern.compile("\\.dataFetcher\\(\"([^\"]+)\"\\s*,\\s*([^)]+)\\)", Pattern.DOTALL);
        Matcher matcher = pattern.matcher(normalized);

        // Also look for newTypeWiring to determine if Query/Mutation vs type fields
        Pattern typeWiringPattern = Pattern.compile("newTypeWiring\\(\"([^\"]+)\"\\)");
        Matcher typeWiringMatcher = typeWiringPattern.matcher(normalized);

        Map<String, Set<String>> typeToFields = new LinkedHashMap<>();
        String currentType = null;

        // Parse type wirings and their fields
        int lastPos = 0;
        while (typeWiringMatcher.find(lastPos)) {
            currentType = typeWiringMatcher.group(1);
            int typeWiringStart = typeWiringMatcher.end();

            // Find all dataFetcher calls for this type (until the next newTypeWiring or end)
            int nextTypeWiring = normalized.indexOf("newTypeWiring", typeWiringStart);
            if (nextTypeWiring == -1) nextTypeWiring = normalized.length();

            Matcher fieldMatcher = pattern.matcher(normalized.substring(typeWiringStart, nextTypeWiring));
            while (fieldMatcher.find()) {
                String fieldName = fieldMatcher.group(1);
                String fetcherExpr = fieldMatcher.group(2).trim();

                String kind = (currentType.equals("Query") || currentType.equals("Mutation"))
                    ? "graphql-root-field"
                    : "graphql-type-field";

                String display = currentType + "." + fieldName + " (in " + className + ")";

                EntryPoint ep = new EntryPoint(kind, display, file, fetcherExpr);
                ep.fetcher = fetcherExpr;
                addEntryPoint(kind, ep);
            }

            lastPos = typeWiringMatcher.end();
        }
    }

    private void extractRestControllers(CompilationUnit cu, String file) {
        cu.accept(new ASTVisitor() {
            @Override
            public boolean visit(TypeDeclaration node) {
                boolean isRestController = hasAnnotation(node.modifiers(), "RestController");
                if (isRestController) {
                    // Extract mapping methods
                    for (MethodDeclaration method : node.getMethods()) {
                        String mapping = getMapping(method.modifiers());
                        if (mapping != null) {
                            String display = mapping + " (in " + node.getName().getIdentifier() + ")";
                            addEntryPoint("rest", new EntryPoint("rest", display, file, method.getName().getIdentifier()));
                        }
                    }
                }
                return true;
            }
        });
    }

    private void extractServletFilters(CompilationUnit cu, String file) {
        cu.accept(new ASTVisitor() {
            @Override
            public boolean visit(TypeDeclaration node) {
                boolean isFilter = false;

                // Check superclass for OncePerRequestFilter
                if (node.getSuperclassType() != null) {
                    String superclass = node.getSuperclassType().toString();
                    if (superclass.contains("OncePerRequestFilter") || superclass.contains("Filter")) {
                        isFilter = true;
                    }
                }

                // Check interfaces for Filter
                if (!isFilter && node.superInterfaceTypes() != null) {
                    for (Object iface : node.superInterfaceTypes()) {
                        String ifaceName = iface.toString();
                        if (ifaceName.equals("Filter") || ifaceName.endsWith(".Filter")) {
                            isFilter = true;
                            break;
                        }
                    }
                }

                if (isFilter) {
                    String display = node.getName().getIdentifier();
                    addEntryPoint("filter", new EntryPoint("filter", display, file, "doFilter"));
                }

                return true;
            }
        });
    }

    private void extractExceptionHandlers(CompilationUnit cu, String file) {
        cu.accept(new ASTVisitor() {
            @Override
            public boolean visit(TypeDeclaration node) {
                // Check for both @ControllerAdvice and @RestControllerAdvice
                boolean isControllerAdvice = hasAnnotation(node.modifiers(), "ControllerAdvice") ||
                                             hasAnnotation(node.modifiers(), "RestControllerAdvice");

                if (isControllerAdvice) {
                    for (MethodDeclaration method : node.getMethods()) {
                        if (hasAnnotation(method.modifiers(), "ExceptionHandler")) {
                            String display = node.getName().getIdentifier() + "#" + method.getName().getIdentifier();
                            addEntryPoint("error-handler", new EntryPoint("error-handler", display, file, method.getName().getIdentifier()));
                        }
                    }
                }
                return true;
            }
        });
    }

    private void extractFlywayMigrations(CompilationUnit cu, String file) {
        // Flyway migrations match pattern V<number>__<description>.java
        if (file.matches(".*V\\d+__.*\\.java")) {
            String migrationName = file.substring(file.lastIndexOf('/') + 1, file.length() - 5);
            addEntryPoint("migration", new EntryPoint("migration", migrationName, file, "migrate"));
        }
    }

    private void extractBackgroundTasks(CompilationUnit cu, String file, String content) {
        // Look for schedule* calls and new Thread(
        if (content.contains("schedule") || content.contains("new Thread(")) {
            cu.accept(new ASTVisitor() {
                @Override
                public boolean visit(MethodInvocation node) {
                    String methodName = node.getName().getIdentifier();
                    if (methodName.startsWith("schedule")) {
                        addEntryPoint("background", new EntryPoint("background", "scheduled in " + file, file, methodName));
                    }
                    return true;
                }

                @Override
                public boolean visit(ClassInstanceCreation node) {
                    if (node.getType().toString().contains("Thread")) {
                        addEntryPoint("background", new EntryPoint("background", "thread in " + file, file, "run"));
                    }
                    return true;
                }
            });
        }
    }

    private void extractLifecycleCallbacks(CompilationUnit cu, String file) {
        cu.accept(new ASTVisitor() {
            @Override
            public boolean visit(MethodDeclaration node) {
                if (hasAnnotation(node.modifiers(), "PostConstruct") ||
                    hasAnnotation(node.modifiers(), "PreDestroy")) {
                    String display = file + "#" + node.getName().getIdentifier();
                    addEntryPoint("lifecycle", new EntryPoint("lifecycle", display, file, node.getName().getIdentifier()));
                }
                return true;
            }
        });
    }

    private void extractMainMethods(CompilationUnit cu, String file) {
        cu.accept(new ASTVisitor() {
            @Override
            public boolean visit(MethodDeclaration node) {
                if ("main".equals(node.getName().getIdentifier())) {
                    if (Modifier.isStatic(node.getModifiers()) && Modifier.isPublic(node.getModifiers())) {
                        String className = getEnclosingClassName(node);
                        addEntryPoint("main", new EntryPoint("main", className, file, "main"));
                    }
                }
                return true;
            }
        });
    }

    private void extractTestMethods(CompilationUnit cu, String file) {
        cu.accept(new ASTVisitor() {
            @Override
            public boolean visit(MethodDeclaration node) {
                if (hasAnnotation(node.modifiers(), "Test")) {
                    String className = getEnclosingClassName(node);
                    String display = className + "#" + node.getName().getIdentifier();
                    addEntryPoint("test", new EntryPoint("test", display, file, node.getName().getIdentifier()));
                }
                return true;
            }
        });
    }

    private boolean hasAnnotation(List modifiers, String annotationName) {
        for (Object mod : modifiers) {
            if (mod instanceof Annotation) {
                String name = ((Annotation) mod).getTypeName().toString();
                if (name.equals(annotationName) || name.endsWith("." + annotationName)) {
                    return true;
                }
            }
        }
        return false;
    }

    private String getMapping(List modifiers) {
        for (Object mod : modifiers) {
            if (mod instanceof Annotation) {
                Annotation ann = (Annotation) mod;
                String name = ann.getTypeName().toString();
                if (name.contains("Mapping")) {
                    // Extract value
                    if (ann instanceof SingleMemberAnnotation) {
                        return ((SingleMemberAnnotation) ann).getValue().toString();
                    } else if (ann instanceof NormalAnnotation) {
                        NormalAnnotation normal = (NormalAnnotation) ann;
                        for (Object pair : normal.values()) {
                            MemberValuePair mvp = (MemberValuePair) pair;
                            if ("value".equals(mvp.getName().getIdentifier()) || "path".equals(mvp.getName().getIdentifier())) {
                                return mvp.getValue().toString();
                            }
                        }
                    }
                    return name; // Fallback to annotation name
                }
            }
        }
        return null;
    }

    private String getEnclosingClassName(MethodDeclaration node) {
        ASTNode parent = node.getParent();
        while (parent != null && !(parent instanceof TypeDeclaration)) {
            parent = parent.getParent();
        }
        if (parent instanceof TypeDeclaration) {
            return ((TypeDeclaration) parent).getName().getIdentifier();
        }
        return "?";
    }

    private void addEntryPoint(String kind, EntryPoint ep) {
        entryPoints.computeIfAbsent(kind, k -> new ArrayList<>()).add(ep);
    }

    public Map<String, List<EntryPoint>> getEntryPoints() {
        return entryPoints;
    }

    public void reportCounts() {
        System.out.println("\n=== Entry Point Counts ===\n");

        int total = 0;
        for (Map.Entry<String, List<EntryPoint>> entry : entryPoints.entrySet()) {
            int count = entry.getValue().size();
            total += count;
            System.out.println(String.format("%-20s: %4d", entry.getKey(), count));
        }

        System.out.println(String.format("%-20s: %4d", "TOTAL", total));
    }

    /**
     * Analyzes and reports factory fetcher patterns with evidence.
     */
    public void reportFactoryFetchers() {
        System.out.println("\n=== Factory Fetcher Analysis ===\n");

        List<EntryPoint> graphqlFields = new ArrayList<>();
        graphqlFields.addAll(entryPoints.getOrDefault("graphql-root-field", Collections.emptyList()));
        graphqlFields.addAll(entryPoints.getOrDefault("graphql-type-field", Collections.emptyList()));

        // Pattern for factory calls: commonFetchers_.method(Class.class)
        Pattern factoryPattern = Pattern.compile("(\\w+_?\\.\\w+)\\s*\\(\\s*(\\w+)\\.class\\s*\\)");

        Map<String, List<String>> factoryToFields = new LinkedHashMap<>();
        int totalFactoryUsages = 0;

        for (EntryPoint ep : graphqlFields) {
            if (ep.fetcher != null) {
                Matcher m = factoryPattern.matcher(ep.fetcher);
                if (m.find()) {
                    String factoryCall = m.group(1);  // e.g., "commonFetchers_.org"
                    String entityClass = m.group(2);  // e.g., "Experiment"

                    String key = factoryCall + "(" + entityClass + ".class)";
                    factoryToFields.computeIfAbsent(key, k -> new ArrayList<>()).add(ep.display);
                    totalFactoryUsages++;
                }
            }
        }

        System.out.println("Total GraphQL fields using factory pattern: " + totalFactoryUsages + " / " + graphqlFields.size());
        System.out.println("Distinct factory calls: " + factoryToFields.size());
        System.out.println();

        if (!factoryToFields.isEmpty()) {
            System.out.println("Factory pattern evidence (top 10):");
            factoryToFields.entrySet().stream()
                .sorted((a, b) -> Integer.compare(b.getValue().size(), a.getValue().size()))
                .limit(10)
                .forEach(entry -> {
                    System.out.println("  " + entry.getKey() + " -> " + entry.getValue().size() + " fields");
                    entry.getValue().stream().limit(3).forEach(field ->
                        System.out.println("    - " + field));
                    if (entry.getValue().size() > 3) {
                        System.out.println("    ... and " + (entry.getValue().size() - 3) + " more");
                    }
                });
        } else {
            System.out.println("No factory fetcher patterns detected.");
            System.out.println("Pattern searched: factoryObject.method(Class.class)");
        }
    }

    public static class EntryPoint {
        public final String kind;
        public final String display;
        public final String file;
        public final String method;
        public String fetcher;  // For GraphQL fetchers

        public EntryPoint(String kind, String display, String file, String method) {
            this.kind = kind;
            this.display = display;
            this.file = file;
            this.method = method;
        }

        @Override
        public String toString() {
            return kind + ": " + display + " (" + file + ")";
        }
    }
}
