package dev.joao.skeptic.spike.s6;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Main class for S6 spike - Entry point extraction from netspring.
 */
public class Main {

    public static void main(String[] args) {
        try {
            System.out.println("=== S6: Entry Point Extraction ===\n");

            Path netspringSrc = Path.of(System.getProperty("netspring.src"));
            Path outputDir = Path.of(System.getProperty("output.dir"));

            System.out.println("Source root: " + netspringSrc);
            System.out.println("Output dir: " + outputDir);
            System.out.println();

            if (!Files.exists(netspringSrc)) {
                System.err.println("ERROR: Source root does not exist: " + netspringSrc);
                System.err.println("Run S1 first to extract netspring sources");
                System.exit(1);
            }

            Files.createDirectories(outputDir);

            // Extract entry points
            long startTime = System.currentTimeMillis();
            EntryPointExtractor extractor = new EntryPointExtractor(netspringSrc);
            extractor.extract();
            long endTime = System.currentTimeMillis();

            double durationSeconds = (endTime - startTime) / 1000.0;
            System.out.println("Extraction completed in " + String.format("%.2f", durationSeconds) + " seconds");

            // Report counts
            extractor.reportCounts();

            // Compare with DESIGN §1.4 expected counts
            System.out.println("\n=== Comparison with DESIGN §1.4 (at commit 6e42f46d14) ===\n");
            compareWithDesign(extractor.getEntryPoints());

            // Analyze factory fetcher patterns
            extractor.reportFactoryFetchers();

            // Cross-check GraphQL root fields against schema
            List<EntryPointExtractor.EntryPoint> rootFields =
                extractor.getEntryPoints().getOrDefault("graphql-root-field", Collections.emptyList());

            GraphQLSchemaCrossCheck crossCheck = new GraphQLSchemaCrossCheck(netspringSrc);
            crossCheck.crossCheck(rootFields);

            // Write detailed report
            writeDetailedReport(extractor.getEntryPoints(), outputDir.resolve("entry-points.md"));

            // Identify cross-cutting symbols
            identifyCrossCuttingSymbols(extractor.getEntryPoints());

            System.out.println("\nS6 spike completed");

        } catch (Exception e) {
            e.printStackTrace();
            System.exit(1);
        }
    }

    private static void compareWithDesign(Map<String, List<EntryPointExtractor.EntryPoint>> entryPoints) {
        // Expected counts from DESIGN §1.4 (at commit 6e42f46d14)
        Map<String, Integer> expected = new LinkedHashMap<>();
        expected.put("graphql-root-field", 297);  // "297 root fetchers, 293 of them method references"
        expected.put("graphql-type-field", 277);
        expected.put("rest", 37);                  // "37 classes" - we count classes, not methods
        expected.put("filter", 7);
        expected.put("error-handler", 6);          // "6 files"
        expected.put("migration", 11);
        expected.put("background", 16);            // "10 and 6 files" for schedule and thread
        expected.put("lifecycle", 8);              // "8 files"
        expected.put("main", 17);

        System.out.println(String.format("%-25s %10s %10s %10s", "Kind", "Found", "Expected", "Diff"));
        System.out.println("─".repeat(60));

        int totalFound = 0;
        int totalExpected = 0;

        for (String kind : expected.keySet()) {
            int found = entryPoints.getOrDefault(kind, Collections.emptyList()).size();
            int exp = expected.get(kind);
            int diff = found - exp;

            totalFound += found;
            totalExpected += exp;

            String diffStr = diff == 0 ? "=" : (diff > 0 ? "+" + diff : String.valueOf(diff));
            System.out.println(String.format("%-25s %10d %10d %10s", kind, found, exp, diffStr));
        }

        // Also show test count (not in DESIGN table but useful)
        int testCount = entryPoints.getOrDefault("test", Collections.emptyList()).size();
        if (testCount > 0) {
            System.out.println(String.format("%-25s %10d %10s %10s", "test", testCount, "N/A", ""));
        }

        System.out.println("─".repeat(60));
        int totalDiff = totalFound - totalExpected;
        String totalDiffStr = totalDiff == 0 ? "=" : (totalDiff > 0 ? "+" + totalDiff : String.valueOf(totalDiff));
        System.out.println(String.format("%-25s %10d %10d %10s", "TOTAL (excl. tests)", totalFound, totalExpected, totalDiffStr));

        System.out.println("\nNote: Differences expected due to:");
        System.out.println("- Current master (ef82fad3a0) vs DESIGN baseline (6e42f46d14)");
        System.out.println("- Pattern-based extraction without binding resolution");
        System.out.println("- Some kinds count classes, others count methods");
    }

    private static void writeDetailedReport(Map<String, List<EntryPointExtractor.EntryPoint>> entryPoints, Path outputFile) throws IOException {
        StringBuilder report = new StringBuilder();
        report.append("# S6 Entry Points Detailed Report\n\n");

        for (Map.Entry<String, List<EntryPointExtractor.EntryPoint>> entry : entryPoints.entrySet()) {
            String kind = entry.getKey();
            List<EntryPointExtractor.EntryPoint> eps = entry.getValue();

            report.append("## ").append(kind).append(" (").append(eps.size()).append(")\n\n");

            // Sample first 50
            eps.stream().limit(50).forEach(ep -> {
                report.append("- ").append(ep.display).append("\n");
                report.append("  - File: ").append(ep.file).append("\n");
                report.append("  - Method: ").append(ep.method).append("\n");
            });

            if (eps.size() > 50) {
                report.append("\n... and ").append(eps.size() - 50).append(" more\n");
            }

            report.append("\n");
        }

        Files.writeString(outputFile, report.toString());
        System.out.println("\nDetailed report written to: " + outputFile);
    }

    private static void identifyCrossCuttingSymbols(Map<String, List<EntryPointExtractor.EntryPoint>> entryPoints) {
        System.out.println("\n=== Cross-Cutting Symbols ===\n");

        // Identify wrappers (sync/async in GraphQL)
        int syncWrapperCount = 0;
        int asyncWrapperCount = 0;

        for (EntryPointExtractor.EntryPoint ep : entryPoints.getOrDefault("graphql-root-field", Collections.emptyList())) {
            if (ep.fetcher != null) {
                if (ep.fetcher.contains("sync(")) syncWrapperCount++;
                if (ep.fetcher.contains("async(")) asyncWrapperCount++;
            }
        }

        for (EntryPointExtractor.EntryPoint ep : entryPoints.getOrDefault("graphql-type-field", Collections.emptyList())) {
            if (ep.fetcher != null) {
                if (ep.fetcher.contains("sync(")) syncWrapperCount++;
                if (ep.fetcher.contains("async(")) asyncWrapperCount++;
            }
        }

        System.out.println("GraphQL sync wrapper usage: " + syncWrapperCount + " fetchers");
        System.out.println("GraphQL async wrapper usage: " + asyncWrapperCount + " fetchers");

        // Filters affect all matching requests
        int filterCount = entryPoints.getOrDefault("filter", Collections.emptyList()).size();
        System.out.println("Servlet filters: " + filterCount + " (each affects multiple entry points)");

        // Error handlers affect multiple entry points
        int errorHandlerCount = entryPoints.getOrDefault("error-handler", Collections.emptyList()).size();
        System.out.println("Error handlers: " + errorHandlerCount + " (each handles exceptions across endpoints)");

        System.out.println("\nThese cross-cutting symbols should be marked in the index for impact analysis.");
    }
}
