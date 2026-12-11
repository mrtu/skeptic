plugins {
    id("skeptic.java-module")
}

// Allowed module dependencies: IMPLEMENTATION §2.2
dependencies {
    api(project(":core"))
    implementation(libs.jackson.databind)
    implementation(libs.slf4j.api)
    api(project(":store"))
    api(project(":reviewfile"))
    testImplementation(testFixtures(project(":store")))
    testImplementation(testFixtures(project(":core")))
    // ProcessRunners.jdk() for the tests that run the user's own linter (tags skill), in place of a local runner
    testImplementation(project(":cli"))
    // The negative control of NoUnattributedEvents runs a test class through the launcher
    testImplementation(libs.junit.launcher)
    // NoUnattributedEvents (THR-1) reads each test's database, for the findings, workflows and app suites
    testFixturesRuntimeOnly(libs.sqlite.jdbc)
}
