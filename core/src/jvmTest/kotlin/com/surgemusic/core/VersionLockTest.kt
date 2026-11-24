package com.surgemusic.core

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Turns "keep Version.APP in sync" from a comment into an enforced lock: the literal in
 * [Version] must equal `appVersion` from the repo root gradle.properties — the property
 * that also feeds `versionName` (:app-android) and the desktop `packageVersion`
 * (:composeApp). Without this lock the literals drift silently; the desktop installer
 * version already sat a full major ahead of the app (packageVersion 1.5.0 vs app 0.5.0).
 */
class VersionLockTest {

    /** Matches the appVersion property, ignoring whitespace around the `=`; captures the value. */
    private val appVersionLine = Regex("""^\s*appVersion\s*=\s*(\S+)\s*$""")

    @Test
    fun appVersionMatchesGradleProperties() {
        // jvmTest's working dir is the :core module dir (Gradle's Test default), which sits
        // ONE level below the repo root — gradle.properties is "../" from there. Resolved by
        // walking up from user.dir (module dir, repo root, one spare) and requiring an
        // appVersion= line, so the test also holds if a runner ever starts it from the repo
        // root, and can't mistake an ancestor project's gradle.properties for ours.
        val workdir = File(System.getProperty("user.dir")).absoluteFile
        val gradleProperties = generateSequence(workdir) { it.parentFile }
            .take(3)
            .map { it.resolve("gradle.properties") }
            .firstOrNull { file ->
                file.isFile && file.useLines { lines -> lines.any { appVersionLine.matches(it) } }
            }
        assertTrue(
            gradleProperties != null,
            "gradle.properties (with an appVersion entry) not found at or above " +
                "${workdir.absolutePath} — the jvmTest working dir moved, or the " +
                "appVersion line was removed from gradle.properties; repoint this test",
        )
        val appVersion = checkNotNull(gradleProperties).useLines { lines ->
            lines.firstNotNullOfOrNull { appVersionLine.matchEntire(it)?.groupValues?.get(1) }
        }
        assertTrue(
            !appVersion.isNullOrEmpty(),
            "appVersion has no value in ${gradleProperties.absolutePath}",
        )
        assertEquals(
            appVersion,
            Version.APP,
            "Version.APP ('$Version.APP') drifted from gradle.properties appVersion " +
                "('$appVersion') — bump the property, never a literal",
        )
    }
}
