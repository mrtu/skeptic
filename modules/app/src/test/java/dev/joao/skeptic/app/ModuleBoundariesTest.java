package dev.joao.skeptic.app;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import java.util.List;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

/**
 * A module's {@code internal} package is private to it (IMPLEMENTATION §2.3). Gradle already stops a module using
 * modules it doesn't declare. This test, which sees every module, stops it reaching into another's internals.
 */
class ModuleBoundariesTest {

    static final List<String> MODULES = List.of(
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

    // Other modules arrive as jars on this test classpath, so jars must be imported. The package filter keeps
    // third-party code out.
    private static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("dev.joao.skeptic");

    @TestFactory
    List<DynamicTest> noModuleUsesAnotherModulesInternals() {
        return MODULES.stream()
                .map(module -> DynamicTest.dynamicTest(
                        module,
                        () -> noClasses()
                                .that()
                                .resideOutsideOfPackage("dev.joao.skeptic." + module + "..")
                                .should()
                                .dependOnClassesThat()
                                .resideInAPackage("dev.joao.skeptic." + module + ".internal..")
                                .allowEmptyShould(true)
                                .check(CLASSES)))
                .toList();
    }

    @Test
    void onlyAppUsesSpring() {
        noClasses()
                .that()
                .resideOutsideOfPackages("dev.joao.skeptic.app..")
                .and()
                .resideOutsideOfPackages("dev.joao.skeptic.store..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage("org.springframework.boot..", "org.springframework.context..")
                .allowEmptyShould(true)
                .check(CLASSES);
    }
}
