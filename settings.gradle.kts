// KSP is fetched only from Maven Central: some mirrors (e.g. a machine-wide init script's)
// answer 5xx for it, which Gradle treats as fatal instead of trying the next repository.
fun RepositoryHandler.kspFromCentralOnly() =
    withType(MavenArtifactRepository::class.java).configureEach {
        if (!url.toString().startsWith("https://repo.maven.apache.org/maven2")) {
            content { excludeGroup("com.google.devtools.ksp") }
        }
    }

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
        withType(MavenArtifactRepository::class.java).configureEach {
            if (!url.toString().startsWith("https://repo.maven.apache.org/maven2")) {
                content { excludeGroup("com.google.devtools.ksp") }
            }
        }
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories {
        google()
        mavenCentral()
        kspFromCentralOnly()
    }
}
rootProject.name = "Bucket"
include(":app")
