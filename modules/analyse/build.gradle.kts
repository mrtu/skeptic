plugins {
    id("skeptic.java-module")
}

// Allowed module dependencies: IMPLEMENTATION §2.2
dependencies {
    api(project(":core"))
    implementation(libs.jackson.databind)
    // The schema signals parse GraphQL schema files at both sides (ANA-3, coordinator grant)
    implementation(libs.graphql.java)
    testImplementation(testFixtures(project(":core")))
}

// The signal name rules sit next to the class that reads them, in the package ANA-3 owns
tasks.processResources {
    from("src/main/java") {
        include("dev/joao/skeptic/analyse/internal/signals/*.json")
    }
}
