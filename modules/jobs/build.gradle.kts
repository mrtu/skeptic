plugins {
    id("skeptic.java-module")
}

// Allowed module dependencies: IMPLEMENTATION §2.2
dependencies {
    api(project(":core"))
    api(project(":store"))
    implementation(libs.jackson.databind)
    implementation(libs.slf4j.api)
    testImplementation(testFixtures(project(":store")))
    testImplementation(testFixtures(project(":core")))
}
