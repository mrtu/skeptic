plugins {
    id("skeptic.java-module")
}

// Allowed module dependencies: IMPLEMENTATION §2.2
dependencies {
    api(project(":core"))
    api(libs.spring.jdbc)
    api(libs.flyway.core)
    implementation(libs.hikari)
    runtimeOnly(libs.sqlite.jdbc)
    testFixturesApi(libs.spring.jdbc)
    testFixturesImplementation(libs.hikari)
    testRuntimeOnly(libs.sqlite.jdbc)
    testImplementation(testFixtures(project(":core")))
}
