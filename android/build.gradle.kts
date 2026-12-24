plugins {
    // Produce a machine-readable inventory of resolved direct and transitive dependencies.
    id("org.cyclonedx.bom") version "3.6.1"
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
}
