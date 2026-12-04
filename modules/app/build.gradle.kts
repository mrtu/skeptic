plugins {
    id("skeptic.spring-app")
}

// Allowed module dependencies: IMPLEMENTATION §2.2. app may use every module.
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
    api(project(":workflows"))

    implementation(libs.spring.boot.starter.webmvc)
    implementation(libs.spring.boot.starter.jdbc)
    runtimeOnly(libs.sqlite.jdbc)
    annotationProcessor(libs.spring.boot.configuration.processor)
    developmentOnly(libs.spring.boot.devtools)

    testImplementation(libs.spring.boot.starter.webmvc.test)
    testImplementation(libs.spring.boot.starter.jdbc.test)
    testImplementation(libs.archunit)
    testImplementation(testFixtures(project(":core")))
    testImplementation(testFixtures(project(":store")))
}
