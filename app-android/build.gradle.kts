import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.jvm.toolchain.JvmVendorSpec
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    // Explicit KGP (built-in Kotlin is off repo-wide — see gradle.properties); the
    // version matches the KMP plugin's Kotlin exactly (one version per build).
    alias(libs.plugins.kotlin.android)
    // MainActivity hosts setContent (composable lambdas in this module's sources) —
    // the Compose compiler plugin must run here too, not only in :composeApp.
    alias(libs.plugins.kotlin.plugin.compose)
}

android {
    // The namespace must differ from :composeApp's (com.surgemusic.app) — the two
    // modules ship separate R classes; the installed applicationId is unchanged.
    namespace = "com.surgemusic.app.android"
    compileSdk = 37
    defaultConfig {
        applicationId = "com.surgemusic.app"
        minSdk = 29
        targetSdk = 35
        versionCode = 7
        versionName = "0.5.0"
    }
    // :composeApp's androidMain is compiled with jvmTarget 17 — match it so the
    // app's javac/kotlin targets are consistent with the library it consumes.
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // Env-driven release signing: when all four SURGEMUSIC_* vars are present (store
    // upload, CI secret), releases are signed with the real keystore.
    val env = System.getenv()
    val hasReleaseKeystore = env.containsKey("SURGEMUSIC_KEYSTORE_PATH") &&
        env.containsKey("SURGEMUSIC_KEYSTORE_PASSWORD") &&
        env.containsKey("SURGEMUSIC_KEY_ALIAS") &&
        env.containsKey("SURGEMUSIC_KEY_PASSWORD")
    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = file(env["SURGEMUSIC_KEYSTORE_PATH"] ?: "")
                storePassword = env["SURGEMUSIC_KEYSTORE_PASSWORD"]
                keyAlias = env["SURGEMUSIC_KEY_ALIAS"]
                keyPassword = env["SURGEMUSIC_KEY_PASSWORD"]
            }
        }
    }
    buildTypes {
        release {
            // Minification is off: R8 + jlibtorrent/JNI keep rules are unverified; revisit before enabling.
            isMinifyEnabled = false
            // Without the env vars, fall back to the debug keystore — local/CI release
            // builds then produce a debug-signed APK (fine for testing; never for store upload).
            signingConfig = if (hasReleaseKeystore) signingConfigs.getByName("release")
            else signingConfigs.getByName("debug")
        }
    }
    buildFeatures { compose = true }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    // lintVital must not block store packaging during 0.x; run :app-android:lint explicitly when needed.
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
    // Temurin like :core / :composeApp — keeps every module on one JDK build (see the
    // note in :composeApp; the foojay resolver in settings.gradle.kts provisions it).
    jvmToolchain {
        languageVersion = JavaLanguageVersion.of(21)
        vendor = JvmVendorSpec.ADOPTIUM
    }
}

dependencies {
    // The KMP library carries all shared Android code (androidMain actuals, DownloadService,
    // the whole Compose UI); this module is only the launcher shell around it.
    implementation(project(":composeApp"))
    // MainActivity's activity APIs (ComponentActivity, setContent, activity result
    // launchers) — activity-compose is an implementation dep of :composeApp, so it is
    // not on this module's compile classpath and must be declared here.
    implementation(libs.androidx.activity.compose)
    // MainActivity's composable lambdas touch the runtime (SideEffect, collectAsState)
    // and foundation (isSystemInDarkTheme) directly — :composeApp keeps both as
    // implementation deps, so declare the same-version artifacts here.
    implementation(libs.compose.runtime)
    implementation(libs.compose.foundation)
    // The DEBUG_ENQUEUE diagnostic in MainActivity builds a DownloadRequest (:core is
    // likewise an implementation dep of :composeApp — declare it for direct use).
    implementation(project(":core"))
}
