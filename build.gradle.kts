// AGP 8.2.x passt zum gecachten Gradle 8.5; Android Studio 223 (Flamingo)
// kann diese Version nicht oeffnen -> Studio-Update noetig (siehe HANDOFF).
plugins {
    id("com.android.application") version "8.2.2" apply false
    id("org.jetbrains.kotlin.android") version "1.9.22" apply false
    id("com.google.devtools.ksp") version "1.9.22-1.0.17" apply false
}
