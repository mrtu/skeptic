package dev.joao.skeptic.spike.s1;

import org.eclipse.jdt.core.JavaCore;
import org.eclipse.jdt.core.dom.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;

/**
 * Uses Eclipse JDT to parse and bind all Java files in a single batch.
 */
public class JdtBinder {
    static final java.util.Map<String,Integer> PROBLEMS = new java.util.HashMap<>();
    static final int[] ERRORS = {0};

    private final Path sourceRoot;
    private final String[] classpath;
    private final Map<String, CompilationUnit> compilationUnits = new LinkedHashMap<>();
    private final List<String> sourceFiles = new ArrayList<>();
    private final List<String> sourcePaths = new ArrayList<>();
    private final List<String> sourceContents = new ArrayList<>();

    // Statistics
    private int totalFiles = 0;
    private int mainFiles = 0;
    private int testFiles = 0;

    public JdtBinder(Path sourceRoot, String[] classpath) {
        this.sourceRoot = sourceRoot;
        this.classpath = classpath;
    }

    /**
     * Discovers all .java files under the source root.
     */
    public void discoverSources() throws IOException {
        try (Stream<Path> paths = Files.walk(sourceRoot)) {
            paths.filter(p -> p.toString().endsWith(".java"))
                .forEach(p -> {
                    String relativePath = sourceRoot.relativize(p).toString();
                    sourceFiles.add(p.toString());
                    sourcePaths.add(relativePath);

                    // Rough classification of test vs main
                    if (relativePath.contains("/test/") || relativePath.endsWith("Test.java")) {
                        testFiles++;
                    } else {
                        mainFiles++;
                    }
                    totalFiles++;
                });
        }

        System.out.println("Discovered " + totalFiles + " Java files:");
        System.out.println("  Main: " + mainFiles);
        System.out.println("  Test: " + testFiles);
    }

    /**
     * Binds all Java files in a single batch using JDT standalone ASTParser.
     */
    public void bind(BindingExtractor extractor) {
        System.out.println("Creating AST parser for batch binding...");

        ASTParser parser = ASTParser.newParser(AST.getJLSLatest());

        parser.setKind(ASTParser.K_COMPILATION_UNIT);
        parser.setResolveBindings(true);
        parser.setBindingsRecovery(true);
        parser.setStatementsRecovery(true);

        // Set compiler options
        Map<String, String> options = JavaCore.getOptions();
        options.put(JavaCore.COMPILER_COMPLIANCE, JavaCore.VERSION_21);
        options.put(JavaCore.COMPILER_CODEGEN_TARGET_PLATFORM, JavaCore.VERSION_21);
        options.put(JavaCore.COMPILER_SOURCE, JavaCore.VERSION_21);
        parser.setCompilerOptions(options);

        // Set environment with JUST classpath, no sourcepath
        System.out.println("Setting environment with classpath only (" + classpath.length + " jars)...");
        parser.setEnvironment(
            classpath,          // Classpath entries
            null,               // No sourcepath
            null,               // No encodings
            true                // Include running VM bootclasspath
        );

        // Prepare absolute file paths for batch parsing
        String[] sourcePathsArray = sourceFiles.toArray(new String[0]);

        System.out.println("Starting batch AST creation for " + sourcePathsArray.length + " files...");
        System.out.println("Using classpath with " + classpath.length + " jars");
        long startTime = System.currentTimeMillis();

        // Track processed count
        final int[] processedCount = {0};

        // Create ASTs in a single batch with FileASTRequestor
        FileASTRequestor requestor = new FileASTRequestor() {
            @Override
            public void acceptAST(String sourceFilePath, CompilationUnit ast) {
                // Extract from AST immediately and drop reference to save memory
                extractor.extractFromCompilationUnit(sourceFilePath, ast);
                for (org.eclipse.jdt.core.compiler.IProblem pr : ast.getProblems()) {
                    if (!pr.isError()) continue;
                    String args = pr.getArguments().length > 0 ? pr.getArguments()[0] : "";
                    String key = pr.getID() + " " + (pr.getMessage().contains("cannot be resolved") ? pr.getMessage() : pr.getMessage().replaceAll("\\s+", " "));
                    PROBLEMS.merge(key.length() > 160 ? key.substring(0, 160) : key, 1, Integer::sum);
                    ERRORS[0]++;
                }

                processedCount[0]++;
                if (processedCount[0] % 100 == 0) {
                    System.out.println("  Processed " + processedCount[0] + " / " + sourcePathsArray.length + " files...");
                }

                // Don't store the CU - let it be GC'd to save memory
            }
        };

        parser.createASTs(
            sourcePathsArray,
            null,  // encodings for source files
            new String[0],  // No binding keys
            requestor,
            null  // No progress monitor
        );

        System.out.println("COMPILE ERRORS: " + ERRORS[0]);
        PROBLEMS.entrySet().stream().sorted(java.util.Map.Entry.<String,Integer>comparingByValue().reversed()).limit(40)
            .forEach(e -> System.out.println("  " + e.getValue() + "  " + e.getKey()));
        long endTime = System.currentTimeMillis();
        double durationSeconds = (endTime - startTime) / 1000.0;

        System.out.println("Batch AST creation completed in " + String.format("%.2f", durationSeconds) + " seconds");
        System.out.println("Processed " + processedCount[0] + " compilation units");
    }

    public int getTotalFiles() {
        return totalFiles;
    }

    public int getMainFiles() {
        return mainFiles;
    }

    public int getTestFiles() {
        return testFiles;
    }

    public List<String> getSourceFiles() {
        return Collections.unmodifiableList(sourceFiles);
    }

    /**
     * Adds generated source files to the batch.
     */
    public void addGeneratedSources(Path genDir) throws IOException {
        int before = sourceFiles.size();
        try (Stream<Path> paths = Files.walk(genDir)) {
            paths.filter(p -> p.toString().endsWith(".java"))
                .forEach(p -> {
                    sourceFiles.add(p.toString());
                    sourcePaths.add(genDir.relativize(p).toString());
                    totalFiles++;
                    mainFiles++; // Assume generated files are "main"
                });
        }
        int added = sourceFiles.size() - before;
        System.out.println("Added " + added + " generated source files");
    }
}
