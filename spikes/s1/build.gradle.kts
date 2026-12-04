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
    // Eclipse JDT Core for Java parsing and binding
    implementation("org.eclipse.jdt:org.eclipse.jdt.core:3.47.0")

    // JSON parsing for maven_install.json
    implementation("com.google.code.gson:gson:2.11.0")

    // Logging
    implementation("org.slf4j:slf4j-api:2.0.9")
    implementation("org.slf4j:slf4j-simple:2.0.9")
}

application {
    mainClass.set("dev.joao.skeptic.spike.s1.Main")
}

tasks.withType<JavaCompile> {
    options.encoding = "UTF-8"
    options.compilerArgs.addAll(listOf("-Xlint:unchecked", "-Xlint:deprecation"))
}

tasks.named<JavaExec>("run") {
    // Set heap size for the spike
    jvmArgs("-Xmx4g", "-Xms4g")

    // Pass system properties to control the spike behaviour
    systemProperty("netspring.root", System.getProperty("netspring.root", "/Users/joao.rodrigues/IdeaProjects/netspring"))
    systemProperty("bazel.cache", System.getProperty("bazel.cache", "/private/var/tmp/_bazel_joao.rodrigues/cache/repos/v1/content_addressable/sha256"))
    systemProperty("output.dir", System.getProperty("output.dir", project.file("out").absolutePath))
}
