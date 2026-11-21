package com.surgemusic.app.downloads

import android.content.Context
import android.content.Intent
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Android "Open folder" (Downloaded tab): deep-links a file manager to the release's
 * album directory — [MediaStoreLibrary.documentUriOf] builds the externalstorage document
 * Uri for the album dir; the ACTION_VIEW intent carries the directory mime and
 * EXTRA_INITIAL_URI so the system Files app (and most OEM file managers) lands inside
 * the folder. Anything that goes wrong (no file manager on the device, unknown root)
 * fails the Result; the screen banners it like every other LibraryMessage.
 */
class MediaStoreRevealer(
    private val context: Context,
    private val library: MediaStoreLibrary,
) {

    suspend fun reveal(release: DownloadedRelease): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val uri = library.documentUriOf(release)
                ?: error("unknown library root ${release.rootId}")
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "vnd.android.document/directory")
                putExtra(DocumentsContract.EXTRA_INITIAL_URI, uri.toString())
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            context.startActivity(intent)
        }
    }
}
