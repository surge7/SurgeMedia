package com.surgemusic.core.downloads

/**
 * One home for the media extensions both finalizers classify by — androidMain's
 * `MediaFiles` and desktopMain's `DesktopFinalizer` select a staged torrent's media
 * files against these sets. Platform finalizers keep their platform-specific extras:
 * MediaFiles keeps `videoMimes` and the MediaStore collection roots; DesktopFinalizer
 * keeps its classify() and move logic.
 */
object MediaExtensions {

    val AUDIO: Set<String> = setOf("flac", "mp3", "ogg", "oga", "wav", "m4a", "aac", "ape", "wv", "opus")

    val IMAGE: Set<String> = setOf("jpg", "jpeg", "png", "webp")

    val VIDEO: Set<String> = setOf(
        "mkv", "mp4", "m4v", "webm", "avi", "mov", "ts", "m2ts", "mpg", "mpeg", "vob", "wmv", "flv", "3gp",
    )
}
