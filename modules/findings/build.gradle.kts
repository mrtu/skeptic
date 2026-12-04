plugins {
    id("skeptic.java-module")
}

// Allowed module dependencies: IMPLEMENTATION §2.2
dependencies {
    api(project(":core"))
    implementation(libs.jackson.databind)
    api(project(":store"))
    api(project(":reviewfile"))
    testImplementation(testFixtures(project(":store")))
    testImplementation(testFixtures(project(":core")))
}
