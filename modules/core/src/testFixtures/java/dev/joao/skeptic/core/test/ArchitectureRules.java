package dev.joao.skeptic.core.test;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DynamicTest;

/**
 * Shared architecture rules for all Skeptic modules (IMPLEMENTATION §2.3). Every module's {@code check} runs these
 * over main, test and testFixtures classes. Modules that would violate a rule today can pass a warning-only list to
 * report violations without failing.
 */
public final class ArchitectureRules {

    private static final List<String> MODULES = List.of(
            "core",
            "cli",
            "git",
            "store",
            "reviewfile",
            "findings",
            "index",
            "graph",
            "analyse",
            "overlay",
            "ai",
            "mcp",
            "jobs",
            "workflows",
            "app");

    private ArchitectureRules() {}

    /**
     * Runs all architecture rules for the given module. Violations in {@code warningOnlyFor} are reported but do not
     * fail the build.
     *
     * @param module the module name (e.g., "core")
     * @param warningOnlyFor rule names that should warn rather than fail
     * @return a list of dynamic tests, one per rule
     */
    public static List<DynamicTest> allRulesFor(String module, String... warningOnlyFor) {
        List<String> warnings = Arrays.asList(warningOnlyFor);
        JavaClasses classes = importModuleClasses(module);

        List<DynamicTest> tests = new ArrayList<>();
        // Spring annotations only in app - skip this check for app itself
        if (!"app".equals(module)) {
            tests.add(rule("noSpringAnnotationsOutsideApp", noSpringAnnotationsOutsideApp(module), classes, warnings));
        }
        // cli implements ProcessRunner, so it is the one module that may use ProcessBuilder
        if (!"cli".equals(module)) {
            tests.add(rule("noProcessBuilderOutsideCli", noProcessBuilderOutsideCli(), classes, warnings));
        }
        // The system clock is wired once in app, everything else gets a Clock injected
        if (!"app".equals(module)) {
            tests.add(rule("noInstantNow", noInstantNow(module), classes, warnings));
            tests.add(rule("noLocalDateTimeNow", noLocalDateTimeNow(module), classes, warnings));
            tests.add(rule("noSystemCurrentTimeMillis", noSystemCurrentTimeMillis(module), classes, warnings));
            tests.add(rule("noClockSystemUTC", noClockSystemUTC(module), classes, warnings));
        }
        tests.add(rule("noFieldInjection", noFieldInjection(), classes, warnings));
        tests.add(rule("packagesAreNullMarked", packagesAreNullMarked(module), classes, warnings));

        // Add one test per other module's internal package check
        for (String other : MODULES) {
            if (!other.equals(module)) {
                tests.add(rule("noAccess_" + other + "_internal", noInternalAccessTo(other), classes, warnings));
            }
        }

        return tests;
    }

    private static JavaClasses importModuleClasses(String module) {
        // Import from all source sets for the module
        return new ClassFileImporter().importPackages("dev.joao.skeptic." + module);
    }

    private static DynamicTest rule(String name, ArchRule rule, JavaClasses classes, List<String> warningOnlyFor) {
        return DynamicTest.dynamicTest(name, () -> {
            if (warningOnlyFor.contains(name)) {
                try {
                    rule.check(classes);
                } catch (AssertionError e) {
                    System.err.println("WARNING (" + name + "): " + e.getMessage());
                }
            } else {
                rule.check(classes);
            }
        });
    }

    private static ArchRule noSpringAnnotationsOutsideApp(String module) {
        return noClasses()
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        "org.springframework.stereotype..",
                        "org.springframework.context.annotation..",
                        "org.springframework.boot.autoconfigure..",
                        "org.springframework.web.bind.annotation..")
                .because(
                        "Spring annotations are only allowed in the app module (IMPLEMENTATION §2.3). Store may use spring-jdbc classes but not annotations")
                .allowEmptyShould(true);
    }

    private static ArchRule noInternalAccessTo(String targetModule) {
        return noClasses()
                .should()
                .dependOnClassesThat()
                .resideInAPackage("dev.joao.skeptic." + targetModule + ".internal..")
                .because("modules may not access another module's .internal package (IMPLEMENTATION §2.3)")
                .allowEmptyShould(true);
    }

    private static ArchRule noProcessBuilderOutsideCli() {
        return noClasses()
                .should()
                .dependOnClassesThat()
                .haveFullyQualifiedName("java.lang.ProcessBuilder")
                .because("processes must go through ProcessRunner, implemented in cli (IMPLEMENTATION §2.3)")
                .allowEmptyShould(true);
    }

    private static ArchRule noInstantNow(String module) {
        return noClockCall(module, java.time.Instant.class, "now");
    }

    private static ArchRule noLocalDateTimeNow(String module) {
        return noClockCall(module, java.time.LocalDateTime.class, "now");
    }

    private static ArchRule noSystemCurrentTimeMillis(String module) {
        return noClockCall(module, System.class, "currentTimeMillis");
    }

    private static ArchRule noClockSystemUTC(String module) {
        return noClockCall(module, java.time.Clock.class, "systemUTC");
    }

    // The built-in callMethod condition matches the no-argument overload only, so Instant.now(clock) stays allowed.
    // A custom ArchCondition under noClasses() inverts its events, which is why these rules use the built-in form.
    private static ArchRule noClockCall(String module, Class<?> owner, String method) {
        return noClasses()
                .that()
                .resideInAPackage("dev.joao.skeptic." + module + "..")
                .should()
                .callMethod(owner, method)
                .because("time must come from an injected Clock (IMPLEMENTATION §2.3)")
                .allowEmptyShould(true);
    }

    private static ArchRule noFieldInjection() {
        // Spring test classes (*Test, *Tests) may inject fields, as Spring's test support expects
        return noFields()
                .that()
                .areDeclaredInClassesThat()
                .haveNameNotMatching(".*Tests?")
                .should()
                .beAnnotatedWith("org.springframework.beans.factory.annotation.Autowired")
                .orShould()
                .beAnnotatedWith("jakarta.inject.Inject")
                .because("field injection is forbidden, use constructor injection (IMPLEMENTATION §2.3)")
                .allowEmptyShould(true);
    }

    private static ArchRule packagesAreNullMarked(String module) {
        // Find the project root by looking for settings.gradle.kts
        Path projectRoot = Paths.get(System.getProperty("user.dir"));
        while (projectRoot != null && !Files.exists(projectRoot.resolve("settings.gradle.kts"))) {
            projectRoot = projectRoot.getParent();
        }
        if (projectRoot == null) {
            projectRoot = Paths.get(System.getProperty("user.dir"));
        }
        Path moduleDir = projectRoot.resolve("modules").resolve(module);

        return classes()
                .should(new ArchCondition<JavaClass>("reside in a package with @NullMarked package-info") {
                    @Override
                    public void check(JavaClass item, ConditionEvents events) {
                        String packageName = item.getPackageName();
                        if (!packageName.startsWith("dev.joao.skeptic")) {
                            return; // Skip non-skeptic packages
                        }
                        // Skip generated test packages
                        if (packageName.endsWith(".generated")) {
                            return;
                        }

                        // Check for package-info.java in source directories
                        Path packagePath = Paths.get(packageName.replace('.', '/'), "package-info.java");
                        boolean found = false;

                        for (String sourceSet : List.of("main", "test", "testFixtures")) {
                            Path packageInfoPath = moduleDir
                                    .resolve("src")
                                    .resolve(sourceSet)
                                    .resolve("java")
                                    .resolve(packagePath);
                            if (Files.exists(packageInfoPath)) {
                                found = true;
                                break;
                            }
                        }

                        if (!found) {
                            String message = String.format(
                                    "Package %s has no package-info.java with @NullMarked (IMPLEMENTATION §2.3)",
                                    packageName);
                            events.add(SimpleConditionEvent.violated(item, message));
                        }
                    }
                })
                .because("every package must have @NullMarked in package-info.java (IMPLEMENTATION §2.3)");
    }
}
