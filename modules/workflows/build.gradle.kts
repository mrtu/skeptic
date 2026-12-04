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
}
