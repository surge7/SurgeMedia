package com.surgemusic.core

/**
 * The app version. The single source of truth is `appVersion` in the repo root
 * gradle.properties (it also feeds `versionName` in :app-android and the desktop
 * `packageVersion` in :composeApp); this literal is kept in lock with it — enforced by
 * VersionLockTest in jvmTest. Bump the property, never this literal.
 */
object Version { const val APP = "0.5.0" }
