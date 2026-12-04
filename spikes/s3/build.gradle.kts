plugins {
    java
    id("org.springframework.boot") version "4.1.1"
    id("io.spring.dependency-management") version "1.1.7"
}

group = "dev.joao.skeptic.spike"
version = "0.0.1-SNAPSHOT"

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(25)
    }
}

repositories {
    mavenCentral()
}

dependencies {
    // Spring Boot
    implementation("org.springframework.boot:spring-boot-starter-web")
    testImplementation("org.springframework.boot:spring-boot-starter-test")

    // MCP SDK - Jackson 3 variant for Boot 4.1
    implementation("io.modelcontextprotocol.sdk:mcp-core:2.2.0")
    implementation("io.modelcontextprotocol.sdk:mcp-json-jackson3:2.2.0")

    // Jackson (should come from Boot but be explicit)
    implementation("com.fasterxml.jackson.core:jackson-databind")

    // Servlet API (provided by Tomcat)
    compileOnly("jakarta.servlet:jakarta.servlet-api:6.1.0")

    // Logging
    implementation("org.slf4j:slf4j-api")

    // Testing
    testImplementation(platform("org.junit:junit-bom:5.11.4"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test> {
    useJUnitPlatform()
}
