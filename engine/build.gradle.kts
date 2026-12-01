// Projekt Manga Anime Engine, built inside the pinned Suwayomi-Server checkout (see
// ../setup.ps1 / ../setup.sh), which provides the Android compatibility layer, OkHttp/Jsoup
// network helpers and the APK loader.
plugins {
    id(libs.plugins.kotlin.jvm.get().pluginId)
    id(libs.plugins.kotlin.serialization.get().pluginId)
    alias(libs.plugins.shadowjar)
    application
}

/** The engine's own version: the release tag without its "v". CI passes the tag. */
val engineVersion: String = (findProperty("engineVersion") as String?) ?: "0.0.0-dev"

dependencies {
    implementation(project(":server"))
    implementation(project(":AndroidCompat"))
    implementation(project(":AndroidCompat:Config"))
    implementation(project(":server:server-config"))
    implementation(libs.bundles.shared)
    implementation(libs.bundles.okhttp)
    implementation(libs.android.stubs)
    implementation(libs.injekt)
    implementation(libs.bouncycastle)
    implementation(libs.asm)
    // HttpServer in the anime source API serves local video to the player.
    implementation("org.nanohttpd:nanohttpd:2.3.1")
    testImplementation(libs.bundles.sharedTest)
}

application {
    mainClass.set("engine.MainKt")
}

tasks {
    test {
        useJUnitPlatform()
    }

    // The engine reads its version from its own jar's manifest.
    jar {
        manifest { attributes("Implementation-Version" to engineVersion) }
    }

    // One self-contained jar: what a release publishes and the app downloads.
    shadowJar {
        isZip64 = true
        archiveBaseName.set("projektmanga-anime-engine")
        archiveVersion.set(engineVersion)
        archiveClassifier.set("")
        destinationDirectory.set(layout.buildDirectory.dir("release"))
        manifest {
            attributes(
                "Main-Class" to "engine.MainKt",
                "Implementation-Title" to "Projekt Manga Anime Engine",
                "Implementation-Version" to engineVersion,
                "Multi-Release" to true,
            )
        }
        duplicatesStrategy = DuplicatesStrategy.INCLUDE
        mergeServiceFiles("META-INF/services")
        dependencies {
            // As in Suwayomi's own shadowJar: POM-only GraalVM metapackages can't be expanded.
            exclude(dependency("org.graalvm.js:js-community:.*"))
            exclude(dependency("org.graalvm.js:js:.*"))
        }
    }

    // Tries one APK end to end and prints where it breaks (see README).
    register<JavaExec>("probe") {
        group = "application"
        classpath = sourceSets["main"].runtimeClasspath
        mainClass.set("spike.MainKt")
        workingDir = rootProject.projectDir
    }
}
