pluginManagement {
    includeBuild("build-logic")
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

rootProject.name = "skeptic"

// The module list is fixed here (IMPLEMENTATION §2.2) so work packages never need to edit this file.
// Project paths are short (":core") and live under modules/.
val modules = listOf(
    "core", "cli", "git", "store", "reviewfile", "findings", "index", "graph",
    "analyse", "overlay", "ai", "mcp", "jobs", "workflows", "app",
)
modules.forEach { name ->
    include(":$name")
    project(":$name").projectDir = file("modules/$name")
}
