// Every Skeptic module: Java 25, JSpecify, JUnit 5 with tags, Spotless, the Spring Boot BOM for versions.
plugins {
    `java-library`
    `java-test-fixtures`
    id("com.diffplug.spotless")
}

val libs = the<VersionCatalogsExtension>().named("libs")
fun lib(alias: String) = libs.findLibrary(alias).get()
fun version(alias: String) = libs.findVersion(alias).get().requiredVersion

group = "dev.joao"
version = "0.0.1-SNAPSHOT"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

dependencies {
    val bom = platform(lib("spring-boot-bom"))
    val baseConfigurations = listOf(
        "api", "annotationProcessor", "compileOnly",
        "testFixturesApi", "testFixturesCompileOnly", "testAnnotationProcessor", "testCompileOnly",
    )
    for (configuration in baseConfigurations) {
        add(configuration, bom)
    }
    api(lib("jspecify"))
    compileOnly(lib("lombok"))
    annotationProcessor(lib("lombok"))
    testCompileOnly(lib("lombok"))
    testAnnotationProcessor(lib("lombok"))

    // Error Prone with NullAway
    annotationProcessor(lib("error-prone-core"))
    annotationProcessor(lib("nullaway"))
    testAnnotationProcessor(lib("error-prone-core"))
    testAnnotationProcessor(lib("nullaway"))

    testImplementation(lib("junit-jupiter"))
    testImplementation(lib("assertj"))
    testRuntimeOnly(lib("junit-launcher"))
    testFixturesApi(lib("junit-jupiter"))
    testFixturesApi(lib("assertj"))

    // Arch rules from core testFixtures
    testImplementation(testFixtures(project(":core")))
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    val baseArgs = mutableListOf(
        "-parameters",
        "-Xlint:all,-processing,-serial",
        "-Werror"
    )

    // Error Prone with NullAway for main source only (not test fixtures to avoid annotation processor conflicts)
    val isMainCompile = name == "compileJava"
    if (isMainCompile) {
        val errorProneArgs = if (project.name == "core") {
            // Core has EnumOrdinal and ArrayRecordComponent warnings - disable those specific checks
            "-Xplugin:ErrorProne " +
                    "-XepDisableWarningsInGeneratedCode " +
                    "-Xep:EnumOrdinal:OFF " +
                    "-Xep:ArrayRecordComponent:OFF " +
                    "-Xep:NullAway:ERROR " +
                    "-XepOpt:NullAway:AnnotatedPackages=dev.joao.skeptic " +
                    "-XepOpt:NullAway:JSpecifyMode=true"
        } else {
            "-Xplugin:ErrorProne " +
                    "-XepDisableWarningsInGeneratedCode " +
                    "-Xep:NullAway:ERROR " +
                    "-XepOpt:NullAway:AnnotatedPackages=dev.joao.skeptic " +
                    "-XepOpt:NullAway:JSpecifyMode=true"
        }

        baseArgs.addAll(listOf(
            "-XDcompilePolicy=simple",
            "--should-stop=ifError=FLOW",
            errorProneArgs
        ))
        options.isFork = true
        options.forkOptions.jvmArgs = listOf(
            "--add-exports=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED",
            "--add-exports=jdk.compiler/com.sun.tools.javac.file=ALL-UNNAMED",
            "--add-exports=jdk.compiler/com.sun.tools.javac.main=ALL-UNNAMED",
            "--add-exports=jdk.compiler/com.sun.tools.javac.model=ALL-UNNAMED",
            "--add-exports=jdk.compiler/com.sun.tools.javac.parser=ALL-UNNAMED",
            "--add-exports=jdk.compiler/com.sun.tools.javac.processing=ALL-UNNAMED",
            "--add-exports=jdk.compiler/com.sun.tools.javac.tree=ALL-UNNAMED",
            "--add-exports=jdk.compiler/com.sun.tools.javac.util=ALL-UNNAMED",
            "--add-opens=jdk.compiler/com.sun.tools.javac.code=ALL-UNNAMED",
            "--add-opens=jdk.compiler/com.sun.tools.javac.comp=ALL-UNNAMED"
        )
    }

    options.compilerArgs.addAll(baseArgs)
}

spotless {
    java {
        palantirJavaFormat(version("palantir-java-format"))
        removeUnusedImports()
        trimTrailingWhitespace()
        endWithNewline()
    }
}

// Tests that need something outside the repo carry a tag and run only through their own task
// (IMPLEMENTATION §4.2). `check` runs the untagged ones.
val externalTags = listOf("corpus", "skill", "netspring", "live")

// sqlite-jdbc loads a native library, which JDK 25 warns about unless native access is enabled
val enableNativeAccess = "--enable-native-access=ALL-UNNAMED"
val testDataDir = layout.buildDirectory.dir("test-data")

tasks.withType<Test>().configureEach {
    jvmArgs(enableNativeAccess)
    val dataDir = testDataDir
    systemProperty("skeptic.test-data", dataDir.get().asFile.path)
    doFirst { dataDir.get().asFile.deleteRecursively() }
}

tasks.named<Test>("test") {
    useJUnitPlatform { excludeTags(*externalTags.toTypedArray()) }
}

val testSourceSet = the<SourceSetContainer>()["test"]
for (tag in externalTags) {
    tasks.register<Test>("${tag}Test") {
        group = "verification"
        description = "Runs tests tagged '$tag'"
        testClassesDirs = testSourceSet.output.classesDirs
        classpath = testSourceSet.runtimeClasspath
        useJUnitPlatform { includeTags(tag) }
        // Nothing to run in most modules is fine
        filter.isFailOnNoMatchingTests = false
    }
}

// Auto-register architecture test via generated test source
val generatedTestSrc = layout.buildDirectory.dir("generated-test-sources/architecture")
val generateArchitectureTest = tasks.register("generateArchitectureTest") {
    val outputDir = generatedTestSrc.get().asFile
    outputs.dir(outputDir)
    doLast {
        outputDir.mkdirs()
        val packageDir = File(outputDir, "dev/joao/skeptic/${project.name}/generated")
        packageDir.mkdirs()
        val testFile = File(packageDir, "ArchitectureRulesTest.java")
        testFile.writeText("""
            package dev.joao.skeptic.${project.name}.generated;

            import dev.joao.skeptic.core.test.ArchitectureRules;
            import java.util.List;
            import org.junit.jupiter.api.DynamicTest;
            import org.junit.jupiter.api.TestFactory;

            /**
             * Auto-generated architecture rules test for ${project.name} module.
             * Rules are defined in core/testFixtures and run automatically for every module.
             */
            class ArchitectureRulesTest {

                @TestFactory
                List<DynamicTest> architectureRules() {
                    return ArchitectureRules.allRulesFor("${project.name}");
                }
            }

        """.trimIndent())
    }
}

sourceSets.named("test") {
    java.srcDir(generatedTestSrc)
}

tasks.named("compileTestJava") {
    dependsOn(generateArchitectureTest)
}

tasks.named("spotlessJava") {
    dependsOn(generateArchitectureTest)
}
