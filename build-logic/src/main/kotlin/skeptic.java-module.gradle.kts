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
    for (configuration in listOf(
        "api", "annotationProcessor", "compileOnly",
        "testFixturesApi", "testFixturesCompileOnly", "testAnnotationProcessor", "testCompileOnly",
    )) {
        add(configuration, bom)
    }
    api(lib("jspecify"))
    compileOnly(lib("lombok"))
    annotationProcessor(lib("lombok"))
    testCompileOnly(lib("lombok"))
    testAnnotationProcessor(lib("lombok"))

    testImplementation(lib("junit-jupiter"))
    testImplementation(lib("assertj"))
    testRuntimeOnly(lib("junit-launcher"))
    testFixturesApi(lib("junit-jupiter"))
    testFixturesApi(lib("assertj"))
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-parameters", "-Xlint:all,-processing,-serial", "-Werror"))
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
