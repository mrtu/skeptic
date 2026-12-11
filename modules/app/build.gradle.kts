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
    developmentOnly(platform(libs.spring.boot.bom))
    developmentOnly(libs.spring.boot.devtools)

    testImplementation(libs.spring.boot.starter.webmvc.test)
    testImplementation(libs.spring.boot.starter.jdbc.test)
    testImplementation(libs.archunit)
    testImplementation(testFixtures(project(":core")))
    testImplementation(testFixtures(project(":store")))
    // NoUnattributedEvents (THR-1) runs after every app test, by auto-detection (junit-platform.properties)
    testImplementation(testFixtures(project(":findings")))
    testImplementation(libs.json.schema.validator)
}

// Frontend: built with the project's Node (nvm and .nvmrc when available) and bundled into static/
val frontendDir = rootProject.layout.projectDirectory.dir("frontend")

fun yarn(vararg arguments: String) = listOf(
    "bash", "-c",
    """
    nvm_sh="${'$'}{NVM_DIR:-${'$'}HOME/.nvm}/nvm.sh"
    if [ -s "${'$'}nvm_sh" ]; then . "${'$'}nvm_sh" && nvm use >/dev/null; fi
    yarn ${arguments.joinToString(" ")}
    """.trimIndent(),
)

val yarnInstall = tasks.register<Exec>("yarnInstall") {
    group = "frontend"
    description = "Installs frontend dependencies"
    workingDir = frontendDir.asFile
    commandLine(yarn("install", "--frozen-lockfile", "--silent"))
    inputs.files(frontendDir.file("package.json"), frontendDir.file("yarn.lock"))
    outputs.file(frontendDir.file("node_modules/.yarn-integrity"))
}

val frontendBuild = tasks.register<Exec>("frontendBuild") {
    group = "frontend"
    description = "Builds the frontend into frontend/dist"
    dependsOn(yarnInstall)
    workingDir = frontendDir.asFile
    commandLine(yarn("build"))
    inputs.files(
        frontendDir.dir("src"),
        frontendDir.dir("public"),
        frontendDir.file("index.html"),
        frontendDir.file("package.json"),
        frontendDir.file("vite.config.ts"),
        frontendDir.file("vitest.config.ts"),
        frontendDir.files("tsconfig.json", "tsconfig.app.json", "tsconfig.node.json"),
        frontendDir.file("yarn.lock"),
        rootProject.layout.projectDirectory.file("contracts/openapi.yaml"),
    )
    outputs.dir(frontendDir.dir("dist"))
}

// The bundle goes into what ships and what runs, but not into processResources: then :app:test would need Node.
val frontendResources = tasks.register<Sync>("frontendResources") {
    group = "frontend"
    description = "Lays the frontend bundle out as classpath resources under static/"
    from(frontendBuild) {
        into("static")
    }
    into(layout.buildDirectory.dir("frontend-resources"))
}

tasks.named<org.springframework.boot.gradle.tasks.bundling.BootJar>("bootJar") {
    classpath(frontendResources)
}

tasks.named<org.springframework.boot.gradle.tasks.run.BootRun>("bootRun") {
    classpath(frontendResources)
}
