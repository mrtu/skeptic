plugins {
    id("skeptic.java-module")
}

dependencies {
    testFixturesApi(libs.archunit)
}

// Allowed module dependencies: IMPLEMENTATION §2.2
dependencies {
}
