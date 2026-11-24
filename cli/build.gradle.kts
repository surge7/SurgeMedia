import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JvmVendorSpec

plugins {
    alias(libs.plugins.kotlin.jvm)
    application
    // Static analysis with a committed baseline (quality pass E2): existing findings are
    // absorbed by the baseline, new ones fail CI.
    alias(libs.plugins.detekt)
}
// Temurin like :composeApp/:core — one JDK build across all modules.
kotlin {
    jvmToolchain {
        languageVersion = JavaLanguageVersion.of(21)
        vendor = JvmVendorSpec.ADOPTIUM
    }
}
dependencies {
    implementation(project(":core"))
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(kotlin("test"))
}
application { mainClass = "com.surgemusic.cli.MainKt" }

// Static analysis (quality pass E2): detekt's bundled default rules as-is; existing findings
// live in the committed baseline, new ones fail CI.
detekt {
    buildUponDefaultConfig = true
    config.setFrom(rootProject.layout.projectDirectory.file("config/detekt/detekt.yml"))
    baseline = file("$projectDir/config/detekt/baseline.xml")
    source.setFrom("src/main/kotlin")
}

tasks.test {
    // JUnit5 backend: with useJUnitPlatform() configured, kotlin("test") resolves the
    // kotlin-test-junit5 variant instead of the JUnit4 default.
    useJUnitPlatform()
    // Blank reads as "unset" for the isNullOrBlank() env checks in Credentials.kt, so the
    // file-loading tests exercise the injected base dir even on machines that export real
    // RUTRACKER_* values.
    environment("RUTRACKER_COOKIES", "")
    environment("RUTRACKER_USER", "")
    environment("RUTRACKER_PASS", "")
}
