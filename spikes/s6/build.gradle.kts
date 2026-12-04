plugins {
    java
    application
}

group = "dev.joao.skeptic.spike"
version = "1.0-SNAPSHOT"

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

repositories {
    mavenCentral()
}

dependencies {
    // Eclipse JDT for AST parsing
    implementation("org.eclipse.jdt:org.eclipse.jdt.core:3.47.0")

    // GraphQL schema parsing
    implementation("com.graphql-java:graphql-java:21.3")

    // JSON parsing
    implementation("com.google.code.gson:gson:2.11.0")

    // Logging
    implementation("org.slf4j:slf4j-api:2.0.9")
    implementation("org.slf4j:slf4j-simple:2.0.9")

    // Reuse S1 classpath resolver
    implementation(files("../s1/build/classes/java/main"))
}

application {
    mainClass.set("dev.joao.skeptic.spike.s6.MainBindingBased")
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
}

tasks.named<JavaExec>("run") {
    jvmArgs("-Xmx2g")
    systemProperty("netspring.root", System.getProperty("netspring.root", "/Users/joao.rodrigues/IdeaProjects/netspring"))
    systemProperty("netspring.src", System.getProperty("netspring.src", "../s1/out/netspring-src"))
    systemProperty("bazel.cache", System.getProperty("bazel.cache", "/private/var/tmp/_bazel_joao.rodrigues/cache/repos/v1/content_addressable/sha256"))
    systemProperty("output.dir", System.getProperty("output.dir", project.file("out").absolutePath))
}

// Ensure S1 is built first (commented out for standalone builds)
// tasks.named("compileJava") {
//     dependsOn(":s1:classes")
// }
