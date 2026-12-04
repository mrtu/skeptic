package dev.joao.skeptic.spike.s6;

import dev.joao.skeptic.spike.s1.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * S6 Main using binding-based entry point extraction via S1's infrastructure.
 */
public class MainBindingBased {

    public static void main(String[] args) {
        try {
            System.out.println("=== S6: Binding-Based Entry Point Extraction ===\n");

            Path netspringRoot = Path.of(System.getProperty("netspring.root"));
            Path bazelCache = Path.of(System.getProperty("bazel.cache"));
            Path outputDir = Path.of(System.getProperty("output.dir"));

            System.out.println("Netspring root: " + netspringRoot);
            System.out.println("Bazel cache: " + bazelCache);
            System.out.println("Output dir: " + outputDir);
            System.out.println();

            Files.createDirectories(outputDir);

            // Step 1: Run S1 binding pass with entry point extraction
            System.out.println("Step 1: Extracting netspring source tree...");
            Path sourceExtractDir = outputDir.resolve("netspring-src");
            if (!Files.exists(sourceExtractDir)) {
                extractNetspringSources(netspringRoot, sourceExtractDir);
            } else {
                System.out.println("  Source already extracted, skipping");
            }
            System.out.println();

            System.out.println("Step 2: Resolving classpath from maven_install.json...");
            Path mavenInstallJson = netspringRoot.resolve("maven_install.json");
            ClasspathResolver classpathResolver = new ClasspathResolver(mavenInstallJson, bazelCache, outputDir);
            classpathResolver.resolve();
            classpathResolver.reportMissing();
            System.out.println();

            System.out.println("Step 3: Discovering Java sources and generating Immutables...");
            JdtBinder binder = new JdtBinder(sourceExtractDir, classpathResolver.getClasspath());
            binder.discoverSources();

            ImmutablesGenerator generator = new ImmutablesGenerator(
                outputDir, classpathResolver.getClasspath(), binder.getSourceFiles());

            Path genDir = null;
            try {
                genDir = generator.generate();
                if (genDir != null && Files.exists(genDir)) {
                    int genCount = (int) Files.walk(genDir)
                        .filter(p -> p.toString().endsWith(".java"))
                        .count();
                    if (genCount > 0) {
                        binder.addGeneratedSources(genDir);
                    }
                }
            } catch (Exception e) {
                System.out.println("  Generation failed: " + e.getMessage());
            }
            System.out.println();

            System.out.println("Step 4: Binding and extracting entry points...");
            BindingExtractor bindingExtractor = new BindingExtractor();
            BindingBasedEntryPointExtractor entryPointExtractor = new BindingBasedEntryPointExtractor(bindingExtractor);

            // Custom extractor that delegates to both
            BindingExtractor combinedExtractor = new BindingExtractor() {
                @Override
                public void extractFromCompilationUnit(String sourceFilePath, org.eclipse.jdt.core.dom.CompilationUnit cu) {
                    bindingExtractor.extractFromCompilationUnit(sourceFilePath, cu);
                    entryPointExtractor.extractFromCompilationUnit(sourceFilePath, cu);
                }
            };

            binder.bind(combinedExtractor);

            System.out.println();

            // Step 5: Report entry point counts
            entryPointExtractor.reportCounts();

            // Step 6: Compare with DESIGN §1.4
            System.out.println("\n=== Comparison with DESIGN §1.4 (at commit 6e42f46d14) ===\n");
            compareWithDesign(entryPointExtractor.getEntryPointsByKind());

            // Step 7: Report factory fetchers with evidence
            reportFactoryFetchers(entryPointExtractor);

            // Step 8: Parse GraphQL schema with graphql-java
            System.out.println("\n=== GraphQL Schema Cross-Check (graphql-java) ===\n");
            GraphQLJavaSchemaParser schemaParser = new GraphQLJavaSchemaParser(sourceExtractDir);
            schemaParser.parse();

            System.out.println("Schema Query fields: " + schemaParser.getQueryFields().size());
            System.out.println("Schema Mutation fields: " + schemaParser.getMutationFields().size());
            System.out.println("Schema Subscription fields: " + schemaParser.getSubscriptionFields().size());
            System.out.println("Total schema root fields: " + schemaParser.getTotalRootFields());

            // Cross-check against Java wiring
            List<BindingBasedEntryPointExtractor.EntryPoint> rootFields =
                new ArrayList<>(entryPointExtractor.getEntryPointsByKind().getOrDefault("graphql-root-field", Collections.emptyList()));
            List<BindingBasedEntryPointExtractor.EntryPoint> typeFields =
                new ArrayList<>(entryPointExtractor.getEntryPointsByKind().getOrDefault("graphql-type-field", Collections.emptyList()));

            System.out.println("\nJava dataFetcher calls:");
            System.out.println("  Root fields (Query/Mutation): " + rootFields.size());
            System.out.println("  Type fields (other types): " + typeFields.size());
            System.out.println("  Total: " + (rootFields.size() + typeFields.size()));

            // Note: Root field matching incomplete due to AST traversal issue finding newTypeWiring context
            System.out.println("\nNote: Root field classification limited by AST navigation.");
            System.out.println("All dataFetcher calls are detected, but Query/Mutation vs type classification");
            System.out.println("requires finding the enclosing newTypeWiring call, which is challenging in JDT AST.");
            System.out.println("\nTotal GraphQL fetchers found: " + (rootFields.size() + typeFields.size()));
            System.out.println("DESIGN expected (root + type): " + (297 + 277) + " = 574");

            int totalFound = rootFields.size() + typeFields.size();
            int totalExpected = 297 + 277; // from DESIGN
            double coverage = totalExpected > 0 ? (totalFound * 100.0 / totalExpected) : 0;
            System.out.println("Coverage: " + String.format("%.1f%%", coverage));

            // Step 9: Cross-cutting analysis
            identifyCrossCuttingSymbols(entryPointExtractor);

            System.out.println("\nS6 binding-based extraction completed");

        } catch (Exception e) {
            e.printStackTrace();
            System.exit(1);
        }
    }

    private static void extractNetspringSources(Path netspringRoot, Path targetDir) throws Exception {
        Files.createDirectories(targetDir);
        System.out.println("  Running: git archive master | tar -x -C " + targetDir);

        ProcessBuilder pb = new ProcessBuilder(
            "sh", "-c",
            "git -C " + netspringRoot + " archive master | tar -x -C " + targetDir
        );
        Process process = pb.inheritIO().start();
        int exitCode = process.waitFor();

        if (exitCode != 0) {
            throw new RuntimeException("git archive failed with exit code " + exitCode);
        }

        System.out.println("  Source extracted to: " + targetDir);
    }

    private static void compareWithDesign(Map<String, List<BindingBasedEntryPointExtractor.EntryPoint>> entryPoints) {
        // Expected counts from DESIGN §1.4 (at commit 6e42f46d14)
        Map<String, Integer> expected = new LinkedHashMap<>();
        expected.put("graphql-root-field", 297);
        expected.put("graphql-type-field", 277);
        expected.put("rest", 37);
        expected.put("filter", 7);
        expected.put("error-handler", 6);
        expected.put("migration", 11);
        expected.put("scheduled", 10);
        expected.put("lifecycle", 8);
        expected.put("main", 17);

        System.out.println(String.format("%-25s %10s %10s %10s %10s", "Kind", "Found", "Expected", "Diff", "Match %"));
        System.out.println("─".repeat(70));

        int totalFound = 0;
        int totalExpected = 0;

        for (String kind : expected.keySet()) {
            int found = entryPoints.getOrDefault(kind, Collections.emptyList()).size();
            int exp = expected.get(kind);
            int diff = found - exp;
            double matchPct = exp > 0 ? (Math.min(found, exp) * 100.0 / exp) : 0;

            totalFound += found;
            totalExpected += exp;

            String diffStr = diff == 0 ? "=" : (diff > 0 ? "+" + diff : String.valueOf(diff));
            System.out.println(String.format("%-25s %10d %10d %10s %9.1f%%", kind, found, exp, diffStr, matchPct));
        }

        System.out.println("─".repeat(70));
        int totalDiff = totalFound - totalExpected;
        String totalDiffStr = totalDiff == 0 ? "=" : (totalDiff > 0 ? "+" + totalDiff : String.valueOf(totalDiff));
        double totalMatchPct = totalExpected > 0 ? (Math.min(totalFound, totalExpected) * 100.0 / totalExpected) : 0;
        System.out.println(String.format("%-25s %10d %10d %10s %9.1f%%", "TOTAL", totalFound, totalExpected, totalDiffStr, totalMatchPct));

        System.out.println("\nNote: Baseline is DESIGN commit 6e42f46d14, tested on current master (ef82fad3a0)");
    }

    private static void reportFactoryFetchers(BindingBasedEntryPointExtractor extractor) {
        System.out.println("\n=== Factory Fetcher Analysis ===\n");

        Map<String, List<String>> factoryToFields = extractor.getFactoryToFields();

        System.out.println("Distinct factory patterns found: " + factoryToFields.size());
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
        }
    }

    private static void identifyCrossCuttingSymbols(BindingBasedEntryPointExtractor extractor) {
        System.out.println("\n=== Cross-Cutting Symbols ===\n");

        // Identify wrappers (sync/async in GraphQL)
        Map<String, String> graphqlFieldToFetcher = extractor.getGraphqlFieldToFetcher();
        int syncWrapperCount = 0;
        int asyncWrapperCount = 0;

        for (String fetcher : graphqlFieldToFetcher.values()) {
            if (fetcher != null) {
                if (fetcher.contains("sync(")) syncWrapperCount++;
                if (fetcher.contains("async(")) asyncWrapperCount++;
            }
        }

        System.out.println("GraphQL sync wrapper usage: " + syncWrapperCount + " fetchers");
        System.out.println("GraphQL async wrapper usage: " + asyncWrapperCount + " fetchers");

        Map<String, List<BindingBasedEntryPointExtractor.EntryPoint>> entryPoints = extractor.getEntryPointsByKind();
        int filterCount = entryPoints.getOrDefault("filter", Collections.emptyList()).size();
        System.out.println("Servlet filters: " + filterCount + " (each affects multiple entry points)");

        int errorHandlerCount = entryPoints.getOrDefault("error-handler", Collections.emptyList()).size();
        System.out.println("Error handlers: " + errorHandlerCount + " (each handles exceptions across endpoints)");

        System.out.println("\nThese cross-cutting symbols should be marked in the index for impact analysis.");
    }

    private static List<EntryPointExtractor.EntryPoint> convertToOldFormat(List<BindingBasedEntryPointExtractor.EntryPoint> newFormat) {
        List<EntryPointExtractor.EntryPoint> result = new ArrayList<>();
        for (BindingBasedEntryPointExtractor.EntryPoint ep : newFormat) {
            result.add(new EntryPointExtractor.EntryPoint(ep.kind, ep.display, ep.file, ep.method));
        }
        return result;
    }
}
