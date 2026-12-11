plugins {
    id("skeptic.java-module")
}

// Allowed module dependencies: IMPLEMENTATION §2.2
dependencies {
    api(project(":core"))
    api(project(":store"))
    implementation(libs.jdt.core)
    // The GraphQL schema check parses .graphqls files (IDX-2)
    implementation(libs.graphql.java)
    implementation(libs.jackson.databind)
    testImplementation(testFixtures(project(":store")))
    testImplementation(testFixtures(project(":core")))
    // A real ProcessRunner for the netspring smoke only (git archive, javac)
    testImplementation(project(":cli"))
    // The app's read pool (SqliteDataSources.openReaders), for the busy and parallel read tests
    testImplementation(libs.hikari)
    testRuntimeOnly(libs.sqlite.jdbc)
}

// The index must fit a 4 GB JVM (DESIGN §9.2). The netspring smoke runs in S1's 2 GB heap budget.
tasks.withType<Test>().configureEach {
    maxHeapSize = "3g"
}
tasks.named<Test>("netspringTest") {
    maxHeapSize = "2g"
}
