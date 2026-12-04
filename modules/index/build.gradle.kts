plugins {
    id("skeptic.java-module")
}

// Allowed module dependencies: IMPLEMENTATION §2.2
dependencies {
    api(project(":core"))
    api(project(":store"))
    testImplementation(testFixtures(project(":store")))
    testImplementation(testFixtures(project(":core")))
}
