plugins {
    id("skeptic.java-module")
}

// Allowed module dependencies: IMPLEMENTATION §2.2
dependencies {
    api(project(":core"))
    api(project(":cli"))
    api(project(":git"))
    api(project(":store"))
    api(project(":reviewfile"))
    api(project(":findings"))
    api(project(":index"))
    api(project(":graph"))
    api(project(":analyse"))
    api(project(":overlay"))
    api(project(":ai"))
    api(project(":mcp"))
    api(project(":jobs"))
    implementation(libs.jackson.databind)
    testImplementation(testFixtures(project(":store")))
    testImplementation(testFixtures(project(":core")))
    // NoUnattributedEvents and History.seed (THR-1): every workflows test that changes a finding names who did
    testImplementation(testFixtures(project(":findings")))
    // WorkflowsHistoryGuardTest runs a raw change through the launcher, as the findings suite's negative control does
    testImplementation(libs.junit.launcher)
}
