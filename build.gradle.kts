plugins {
    id("com.android.application") version "9.5.3" apply false
    // AGP 9 compiles Kotlin itself; declaring KGP here only pins its version.
    id("org.jetbrains.kotlin.android") version "2.4.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
    id("org.jetbrains.kotlin.plugin.serialization") version "2.4.21" apply false
}

// The sources live on a network share (Z: → NAS), where Gradle cannot reliably delete
// build outputs. Build on the local disk instead.
System.getenv("LOCALAPPDATA")?.let { local ->
    allprojects {
        layout.buildDirectory.set(File(local, "TrainRadarBuild/${project.name}"))
    }
}
