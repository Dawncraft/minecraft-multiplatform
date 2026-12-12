pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}

rootProject.name = "mmp-example"

// Consumes the MMP plugin at the repository root through the composite-build path.
includeBuild("..")
