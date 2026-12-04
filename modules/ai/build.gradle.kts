plugins {
    id("skeptic.java-module")
}

// Allowed module dependencies: IMPLEMENTATION §2.2
dependencies {
    api(project(":core"))
    implementation(libs.json.schema.validator)
    implementation(libs.jackson.databind)
    testImplementation(testFixtures(project(":core")))
    testImplementation(project(":cli"))
}
