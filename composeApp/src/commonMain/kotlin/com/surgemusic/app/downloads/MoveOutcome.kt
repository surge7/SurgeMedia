package com.surgemusic.app.downloads

/**
 * Result of the optional move behind a folder change (Settings ▸ Storage): how many files
 * the platform mover relocated, and how many it left in place — a file already existing in
 * the target is never overwritten (skip-and-keep).
 */
data class MoveOutcome(val moved: Int, val skipped: Int)
