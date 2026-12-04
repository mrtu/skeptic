plugins {
    id("skeptic.java-module")
}

// Allowed module dependencies: IMPLEMENTATION §2.2
dependencies {
    api(project(":core"))
    testImplementation(testFixtures(project(":core")))
    testImplementation(project(":cli"))
}
