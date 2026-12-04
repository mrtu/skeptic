package dev.joao.skeptic.spike.s1;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryUsage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Main class for S1 spike - JDT single-batch bind of netspring.
 */
public class Main {

    public static void main(String[] args) {
        try {
            System.out.println("=== S1: JDT Single-Batch Bind of Netspring ===\n");

            // Get configuration from system properties
            Path netspringRoot = Path.of(System.getProperty("netspring.root"));
            Path bazelCache = Path.of(System.getProperty("bazel.cache"));
            Path outputDir = Path.of(System.getProperty("output.dir"));

            System.out.println("Netspring root: " + netspringRoot);
            System.out.println("Bazel cache: " + bazelCache);
            System.out.println("Output dir: " + outputDir);
            System.out.println();

            // Create output directory
            Files.createDirectories(outputDir);

            // Record start time
            long overallStartTime = System.currentTimeMillis();

            // Step 1: Extract netspring source tree (readonly via git archive)
            System.out.println("Step 1: Extracting netspring source tree...");
            Path sourceExtractDir = outputDir.resolve("netspring-src");
            if (!Files.exists(sourceExtractDir)) {
                extractNetspringSources(netspringRoot, sourceExtractDir);
            } else {
                System.out.println("  Source already extracted, skipping");
            }
            System.out.println();

            // Step 2: Resolve classpath
            System.out.println("Step 2: Resolving classpath from maven_install.json...");
            Path mavenInstallJson = netspringRoot.resolve("maven_install.json");
            ClasspathResolver classpathResolver = new ClasspathResolver(mavenInstallJson, bazelCache, outputDir);
            classpathResolver.resolve();
            classpathResolver.reportMissing();
            System.out.println();

            // Step 3: Discover Java sources
            System.out.println("Step 3: Discovering Java sources...");
            JdtBinder binder = new JdtBinder(sourceExtractDir, classpathResolver.getClasspath());
            binder.discoverSources();
            System.out.println();

            // Step 3a: Generate Immutables sources
            System.out.println("Step 3a: Generating Immutables sources...");
            ImmutablesGenerator generator = new ImmutablesGenerator(
                outputDir, classpathResolver.getClasspath(), binder.getSourceFiles());

            Path genDir = null;
            long genStartTime = System.currentTimeMillis();
            try {
                genDir = generator.generate();
                if (genDir != null && Files.exists(genDir)) {
                    int genCount = (int) Files.walk(genDir)
                        .filter(p -> p.toString().endsWith(".java"))
                        .count();
                    if (genCount == 0) {
                        System.out.println("  Generation produced 0 files, trying fallback...");
                        genDir = null; // Bazel fallback disabled: only covers the last built commit
                    }
                }
            } catch (Exception e) {
                System.out.println("  Generation failed: " + e.getMessage());
                System.out.println("  Attempting fallback to Bazel execroot...");
                try {
                    genDir = null; // Bazel fallback disabled: only covers the last built commit
                } catch (Exception e2) {
                    System.out.println("  Fallback also failed: " + e2.getMessage());
                    System.out.println("  Continuing without generated sources");
                }
            }
            long genDuration = System.currentTimeMillis() - genStartTime;

            if (genDir != null && Files.exists(genDir)) {
                binder.addGeneratedSources(genDir);
            }
            System.out.println("Generation step took " + String.format("%.2f", genDuration / 1000.0) + " seconds");
            System.out.println();

            // Step 4: Parse and bind with JDT
            System.out.println("Step 4: Parsing and binding with JDT (including generated sources)...");
            BindingExtractor extractor = new BindingExtractor();

            // Force GC before starting to establish baseline
            System.gc();
            Thread.sleep(100);

            // Reset peak memory usage on all heap pools
            List<MemoryPoolMXBean> heapPools = new ArrayList<>();
            for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
                if (pool.getType().toString().equals("HEAP")) {
                    pool.resetPeakUsage();
                    heapPools.add(pool);
                }
            }

            long bindStartTime = System.currentTimeMillis();
            binder.bind(extractor);
            long bindEndTime = System.currentTimeMillis();

            // Get peak memory from heap pools
            long peakMemory = 0;
            for (MemoryPoolMXBean pool : heapPools) {
                MemoryUsage peak = pool.getPeakUsage();
                if (peak != null) {
                    peakMemory += peak.getUsed();
                }
            }

            // If peak memory is 0, fall back to current usage
            if (peakMemory == 0) {
                Runtime runtime = Runtime.getRuntime();
                peakMemory = runtime.totalMemory() - runtime.freeMemory();
            }

            double bindDurationSeconds = (bindEndTime - bindStartTime) / 1000.0;
            System.out.println("Binding completed in " + String.format("%.2f", bindDurationSeconds) + " seconds");
            System.out.println("Peak heap usage: " + formatMemory(peakMemory));
            System.out.println();

            // Step 5: Report statistics
            System.out.println("=== RESULTS ===\n");

            System.out.println("## Classpath");
            System.out.println("Resolved jars: " + classpathResolver.getResolvedCount());
            System.out.println("Missing jars: " + classpathResolver.getMissingCount());
            System.out.println();

            System.out.println("## Source Files");
            System.out.println("Total files: " + binder.getTotalFiles());
            System.out.println("Main files: " + binder.getMainFiles());
            System.out.println("Test files: " + binder.getTestFiles());
            System.out.println();

            System.out.println("## Symbols Extracted");
            System.out.println("Total symbols: " + extractor.getSymbols().size());
            System.out.println("References: " + extractor.getReferences().size());
            System.out.println("Override edges: " + extractor.getOverrides().size());
            System.out.println();

            System.out.println("## Call Site Resolution");
            System.out.println("Total call sites: " + extractor.getTotalCallSites());
            System.out.println("Resolved call sites: " + extractor.getResolvedCallSites());
            System.out.println("Unresolved call sites: " + extractor.getUnresolvedCallsTotal());
            System.out.println("Overall resolution rate: " + String.format("%.2f%%", extractor.getOverallResolutionRate() * 100));
            System.out.println();

            // Unresolved call breakdown
            System.out.println("Unresolved call breakdown:");
            System.out.println("  Immutables-generated receiver: " + extractor.getUnresolvedWithImmutablesReceiver());
            System.out.println("  Missing classpath receiver: " + extractor.getUnresolvedWithMissingClasspathReceiver());
            System.out.println("  Unresolved receiver type: " + extractor.getUnresolvedWithUnresolvedReceiver());
            System.out.println("  Implicit-this calls: " + extractor.getUnresolvedImplicitThis());
            System.out.println("  Other causes: " + extractor.getUnresolvedOther());

            if (!extractor.getUnresolvedReceiverTypesByPackage().isEmpty()) {
                System.out.println("\nTop 10 unresolved receiver packages:");
                extractor.getUnresolvedReceiverTypesByPackage().entrySet().stream()
                    .sorted((a, b) -> Integer.compare(b.getValue(), a.getValue()))
                    .limit(10)
                    .forEach(e -> System.out.println("    " + e.getKey() + ": " + e.getValue()));
            }
            System.out.println();

            System.out.println("Netspring-receiver resolution (lenient): " +
                String.format("%.2f%%", extractor.getNetspringReceiverResolutionRate() * 100) +
                " (" + extractor.getResolvedNetspringReceiverCallSites() + " / " + extractor.getNetspringReceiverCallSites() + ")");
            System.out.println("Netspring resolution (strict, all unresolved unless provably non-netspring): " +
                String.format("%.2f%%", extractor.getStrictNetspringResolutionRate() * 100));
            System.out.println("Netspring resolution (excluding Immutables): " +
                String.format("%.2f%%", extractor.getNetspringResolutionRateExcludingImmutables() * 100));
            System.out.println();

            System.out.println("## Performance");
            double totalDurationSeconds = (System.currentTimeMillis() - overallStartTime) / 1000.0;
            System.out.println("Total wall time: " + String.format("%.2f", totalDurationSeconds) + " seconds");
            System.out.println("Binding time: " + String.format("%.2f", bindDurationSeconds) + " seconds");
            System.out.println("Peak heap usage: " + formatMemory(peakMemory));
            System.out.println();

            // Step 6: Extract sample callers/callees for about 20 methods
            System.out.println("Step 6: Extracting sample callers for verification...");
            extractSampleCallers(extractor, outputDir.resolve("callers-sample.md"));
            System.out.println();

            // Step 7: Pass/Fail Assessment
            System.out.println("=== PASS/FAIL ASSESSMENT ===\n");
            // Use strict metric (not circular) - counts all unresolved as netspring unless provably not
            assessCriteria(bindDurationSeconds, peakMemory, extractor.getStrictNetspringResolutionRate(),
                classpathResolver.getMissingCount());

            System.out.println("\nSpike S1 completed successfully");

        } catch (Exception e) {
            e.printStackTrace();
            System.exit(1);
        }
    }

    private static void extractNetspringSources(Path netspringRoot, Path targetDir) throws IOException, InterruptedException {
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

    private static void extractSampleCallers(BindingExtractor extractor, Path outputFile) throws IOException {
        // Pick about 20 representative netspring methods
        List<String> sampleMethods = pickSampleMethods(extractor);

        StringBuilder report = new StringBuilder();
        report.append("# S1 Sample Callers and Callees\n\n");
        report.append("Selected ").append(sampleMethods.size()).append(" representative methods for verification against IntelliJ.\n\n");

        for (String methodId : sampleMethods) {
            report.append("## ").append(methodId).append("\n\n");

            // Find callers (references to this method)
            List<String> callers = new ArrayList<>();
            for (BindingExtractor.ReferenceInfo ref : extractor.getReferences()) {
                if (methodId.equals(ref.targetSymbolId) && ref.fromSymbol != null) {
                    callers.add(ref.fromSymbol + " (" + ref.sourceFile + ":" + ref.line + ")");
                }
            }

            report.append("### Callers (").append(callers.size()).append(")\n\n");
            if (callers.isEmpty()) {
                report.append("(none found)\n\n");
            } else {
                callers.stream().limit(10).forEach(c -> report.append("- ").append(c).append("\n"));
                if (callers.size() > 10) {
                    report.append("- ... and ").append(callers.size() - 10).append(" more\n");
                }
                report.append("\n");
            }

            // Find callees (methods called from this method)
            List<String> callees = new ArrayList<>();
            for (BindingExtractor.ReferenceInfo ref : extractor.getReferences()) {
                if (methodId.equals(ref.fromSymbol) && ref.targetSymbolId != null && !ref.targetSymbolId.startsWith("?")) {
                    callees.add(ref.targetSymbolId + " (" + ref.sourceFile + ":" + ref.line + ")");
                }
            }

            report.append("### Callees (").append(callees.size()).append(")\n\n");
            if (callees.isEmpty()) {
                report.append("(none found)\n\n");
            } else {
                callees.stream().limit(10).forEach(c -> report.append("- ").append(c).append("\n"));
                if (callees.size() > 10) {
                    report.append("- ... and ").append(callees.size() - 10).append(" more\n");
                }
                report.append("\n");
            }

            report.append("---\n\n");
        }

        Files.writeString(outputFile, report.toString());
        System.out.println("  Sample callers written to: " + outputFile);
    }

    private static List<String> pickSampleMethods(BindingExtractor extractor) {
        List<String> samples = new ArrayList<>();
        Map<String, BindingExtractor.SymbolInfo> symbols = extractor.getSymbols();

        // Pick methods from various categories
        List<String> allMethods = symbols.values().stream()
            .filter(s -> s.kind.equals("method"))
            .map(s -> s.id)
            .filter(id -> id.startsWith("io.netspring."))
            .toList();

        // Sample from handlers
        addSamples(samples, allMethods, "handlers.graphql", 5);

        // Sample from services
        addSamples(samples, allMethods, "service", 5);

        // Sample from DAOs
        addSamples(samples, allMethods, "dao", 3);

        // Sample from utilities
        addSamples(samples, allMethods, "util", 3);

        // Sample from rest controllers
        addSamples(samples, allMethods, "rest", 2);

        // Fill up to 20 with any other netspring methods
        for (String method : allMethods) {
            if (samples.size() >= 20) break;
            if (!samples.contains(method)) {
                samples.add(method);
            }
        }

        return samples.subList(0, Math.min(20, samples.size()));
    }

    private static void addSamples(List<String> samples, List<String> allMethods, String keyword, int count) {
        allMethods.stream()
            .filter(m -> m.contains(keyword))
            .limit(count)
            .forEach(samples::add);
    }

    private static void assessCriteria(double bindDurationSeconds, long peakMemory, double netspringResolutionRate, int missingJars) {
        boolean timeBudgetPass = bindDurationSeconds <= 180.0;  // 3 minutes
        boolean memoryBudgetPass = peakMemory <= 4L * 1024 * 1024 * 1024;  // 4 GB
        boolean resolutionPass = netspringResolutionRate >= 0.90;  // 90%

        System.out.println("Time budget (≤ 3 minutes): " + (timeBudgetPass ? "PASS" : "FAIL") +
            " (" + String.format("%.2f", bindDurationSeconds) + "s)");

        System.out.println("Memory budget (≤ 4 GB): " + (memoryBudgetPass ? "PASS" : "FAIL") +
            " (" + formatMemory(peakMemory) + ")");

        System.out.println("Netspring resolution, strict (≥ 90%): " + (resolutionPass ? "PASS" : "FAIL") +
            " (" + String.format("%.2f%%", netspringResolutionRate * 100) + ")");
        System.out.println("  (Strict = all unresolved counted as netspring unless provably not)");

        System.out.println("Missing jars impact: " + (missingJars == 0 ? "None" : missingJars + " jars missing"));

        boolean overallPass = timeBudgetPass && memoryBudgetPass && resolutionPass;
        System.out.println("\nOVERALL: " + (overallPass ? "PASS" : "FAIL"));
    }

    private static String formatMemory(long bytes) {
        if (bytes < 1024) {
            return bytes + " B";
        } else if (bytes < 1024 * 1024) {
            return String.format("%.2f KB", bytes / 1024.0);
        } else if (bytes < 1024 * 1024 * 1024) {
            return String.format("%.2f MB", bytes / (1024.0 * 1024.0));
        } else {
            return String.format("%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0));
        }
    }
}
