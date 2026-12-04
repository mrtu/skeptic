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
     * Reads all source files into memory.
     */
    public void loadSources() throws IOException {
        System.out.println("Loading source contents...");
        for (String sourceFile : sourceFiles) {
            String content = Files.readString(Path.of(sourceFile));
            sourceContents.add(content);
        }
        System.out.println("Loaded " + sourceContents.size() + " source files");
    }

    /**
     * Binds all Java files in a single batch using JDT.
     *
     * Note: Due to JDT API limitations, we parse files one by one but reuse the parser
     * with the same environment to get cross-file type resolution.
     */
    public void bind(BindingExtractor extractor) {
        System.out.println("Creating AST parser...");

        Map<String, String> options = JavaCore.getOptions();
        options.put(JavaCore.COMPILER_COMPLIANCE, JavaCore.VERSION_21);
        options.put(JavaCore.COMPILER_CODEGEN_TARGET_PLATFORM, JavaCore.VERSION_21);
        options.put(JavaCore.COMPILER_SOURCE, JavaCore.VERSION_21);

        System.out.println("Parsing " + sourceFiles.size() + " files...");
        System.out.println("TEMPORARY: Parsing without binding resolution first to test...");
        long startTime = System.currentTimeMillis();

        for (int i = 0; i < Math.min(10, sourceFiles.size()); i++) {  // Test with just 10 files first
            String sourceFile = sourceFiles.get(i);
            String content = sourceContents.get(i);
            String relativePath = sourcePaths.get(i);

            // Create a new parser for each file
            ASTParser parser = ASTParser.newParser(AST.JLS21);
            parser.setKind(ASTParser.K_COMPILATION_UNIT);

            // Try WITHOUT binding resolution first
            parser.setResolveBindings(false);
            parser.setCompilerOptions(options);

            parser.setUnitName(relativePath);
            parser.setSource(content.toCharArray());

            CompilationUnit cu = (CompilationUnit) parser.createAST(null);
            compilationUnits.put(sourceFile, cu);
            extractor.extractFromCompilationUnit(sourceFile, cu);

            System.out.println("  Parsed " + (i + 1) + ": " + relativePath);
        }

        long endTime = System.currentTimeMillis();
        double durationSeconds = (endTime - startTime) / 1000.0;

        System.out.println("Parsing completed in " + String.format("%.2f", durationSeconds) + " seconds");
        System.out.println("Processed " + compilationUnits.size() + " compilation units");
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
}
