plugins {
    id("skeptic.java-module")
}

// Allowed module dependencies: IMPLEMENTATION §2.2
dependencies {
    api(project(":core"))
    api(project(":store"))
    // The overlay's .ai/*.json files and global-index.yaml (read.OverlayReader)
    implementation(libs.jackson.databind)
    implementation(libs.jackson.dataformat.yaml)
    testImplementation(testFixtures(project(":store")))
    testImplementation(testFixtures(project(":core")))
}
