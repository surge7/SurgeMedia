package com.surgemusic.app.ui.library

import com.surgemusic.app.downloads.DownloadedLibrary
import com.surgemusic.app.downloads.DownloadedRelease
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Banner outcome of a delete/refresh action — structured so the screen renders it through
 * the active language ([DeleteFailed]/[RefreshFailed] keep the raw exception message).
 */
sealed interface LibraryMessage {
    data class DeletedFiles(val count: Int) : LibraryMessage
    data class DeletedRelease(val count: Int, val title: String) : LibraryMessage
    data class DeleteFailed(val detail: String?) : LibraryMessage
    data class RefreshFailed(val detail: String?) : LibraryMessage

    /** The platform reveal (Finder/Explorer/Files app) failed — [detail] is the raw cause. */
    data class OpenFolderFailed(val detail: String?) : LibraryMessage
}

/**
 * Downloaded tab view model: what the app has already finalized onto the device's media
 * libraries, read through the platform [DownloadedLibrary] seam — independent of the
 * transfer history ([core DownloadManager] items are in-memory and vanish on restart).
 * Plain class with `StateFlow`s on `Dispatchers.Main`, same shape as DownloadsViewModel.
 *
 * [revealRelease] is the platform seam behind the card's "Open folder" button: opens the
 * release's directory in the OS file manager (desktop: Finder/Explorer/xdg-open; android:
 * the system Files app deep-linked to the album dir). Defaults to a no-op so tests can
 * drive the VM standalone; a failure surfaces as [LibraryMessage.OpenFolderFailed].
 */
class LibraryViewModel(
    private val library: DownloadedLibrary,
    private val revealRelease: suspend (DownloadedRelease) -> Result<Unit> = { Result.success(Unit) },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val _releases = MutableStateFlow<List<DownloadedRelease>>(emptyList())
    val releases: StateFlow<List<DownloadedRelease>> = _releases.asStateFlow()

    private val _loading = MutableStateFlow(false)
    val loading: StateFlow<Boolean> = _loading.asStateFlow()

    /** Last delete/refresh outcome; null = nothing to banner. Dismiss via [consumeMessage]. */
    private val _message = MutableStateFlow<LibraryMessage?>(null)
    val message: StateFlow<LibraryMessage?> = _message.asStateFlow()

    fun consumeMessage() {
        _message.value = null
    }

    fun refresh() {
        if (_loading.value) return
        _loading.value = true
        scope.launch {
            library.list().fold(
                onSuccess = { releases -> _releases.value = releases },
                onFailure = { e ->
                    flash(LibraryMessage.RefreshFailed(e.message ?: e::class.simpleName))
                },
            )
            _loading.value = false
        }
    }

    /** Opens [release]'s folder in the OS file manager; a failure flashes the banner. */
    fun open(release: DownloadedRelease) {
        scope.launch {
            revealRelease(release).onFailure { e ->
                flash(LibraryMessage.OpenFolderFailed(e.message ?: e::class.simpleName))
            }
        }
    }

    /** Deletes [release]'s files, then re-reads the library so the list reflects reality. */
    fun delete(release: DownloadedRelease) {
        scope.launch {
            library.delete(release).fold(
                onSuccess = { n -> flash(LibraryMessage.DeletedRelease(n, release.title)) },
                onFailure = { e -> flash(LibraryMessage.DeleteFailed(e.message ?: e::class.simpleName)) },
            )
            library.list().onSuccess { _releases.value = it }
        }
    }

    fun deleteAll() {
        scope.launch {
            library.deleteAll().fold(
                onSuccess = { n -> flash(LibraryMessage.DeletedFiles(n)) },
                onFailure = { e -> flash(LibraryMessage.DeleteFailed(e.message ?: e::class.simpleName)) },
            )
            library.list().onSuccess { _releases.value = it }
        }
    }

    private fun flash(text: LibraryMessage) {
        _message.value = text
    }
}
