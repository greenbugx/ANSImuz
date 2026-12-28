// Module plugins are declared with versions in app/build.gradle.kts via the version catalog.
// Declaring ktlint or detekt with `apply false` here loads them in the root plugin classloader,
// which lacks the AGP/Kotlin API classes those plugins require.
