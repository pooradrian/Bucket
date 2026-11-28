import java.util.Properties

buildscript {
    // See settings.gradle.kts: keep KSP off mirrors that 5xx (covers init-script buildscript repos).
    repositories.withType(MavenArtifactRepository::class.java).configureEach {
        if (!url.toString().startsWith("https://repo.maven.apache.org/maven2")) {
            content { excludeGroup("com.google.devtools.ksp") }
        }
    }
}

plugins {
    alias(libs.plugins.android.application) apply false
    // Not applied (AGP 9 has built-in Kotlin); pins the Kotlin Gradle plugin version.
    alias(libs.plugins.kotlin.android) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.room) apply false
}

// Optional out-of-tree build dir (local.properties `buildRoot=`), e.g. when the
// checkout sits on a filesystem with short filename limits.
val localProps = Properties().apply {
    rootProject.file("local.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
localProps.getProperty("buildRoot")?.let { root ->
    allprojects {
        layout.buildDirectory.set(File(root, if (this == rootProject) "root" else name))
    }
}
