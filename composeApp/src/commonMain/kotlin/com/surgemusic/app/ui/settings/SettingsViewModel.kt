package com.surgemusic.app.ui.settings

import com.surgemusic.app.AppLanguage
import com.surgemusic.app.ThemeMode
import com.surgemusic.app.downloads.MoveOutcome
import com.surgemusic.app.settings.AppSettings
import com.surgemusic.app.session.Session
import com.surgemusic.app.session.SessionRepository
import com.surgemusic.app.settings.SettingKeys
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Outcome of the last session validation / manual import, mapped to localized text by the
 * screen ([Failed.detail] stays the raw exception message; the empty-cookie import failure
 * is its own outcome so it gets its own wording).
 */
sealed interface ValidationOutcome {
    data object Idle : ValidationOutcome
    data object Ok : ValidationOutcome
    data object CookieHeaderEmpty : ValidationOutcome
    data class Failed(val detail: String?) : ValidationOutcome
}

/**
 * One parked folder change (Settings ▸ Storage): the previous value [from] ("" = built-in
 * default) and the picked value [to] ("" = back to the built-in default on reset). The
 * dialog shows the destination and the move checkbox; confirm applies the setting and,
 * with the box ticked, hands the pair to the platform mover.
 */
data class FolderChange(val isVideo: Boolean, val from: String, val to: String)

/**
 * Outcome of the optional move on a folder change, mapped to localized text by the screen.
 */
sealed interface StorageMessage {
    data class MovedFiles(val moved: Int, val skipped: Int) : StorageMessage
    data class MoveFailed(val detail: String?) : StorageMessage
}

/**
 * Settings view model (plan Task 9): session status + log out, manual cookie import,
 * network preferences, and the injected session-validation probe
 * (`client.search(SearchQuery("test"))` in production). Same pattern as [com.surgemusic.app.ui.search.SearchViewModel]:
 * plain class with `StateFlow`s, constructor-injected suspend function, no lifecycle-viewmodel dependency.
 *
 * Storage folder changes (Settings ▸ Storage) park a [FolderChange] instead of applying
 * immediately: the screen shows the confirm dialog with the "move downloaded files"
 * checkbox, and [confirmFolderChange] applies the setting plus the optional platform move
 * ([moveDownloads]) whose outcome becomes the storage banner.
 */
class SettingsViewModel(
    private val sessionRepository: SessionRepository,
    private val settings: AppSettings,
    private val validateSession: suspend () -> Result<Unit>,
    /** Platform folder picker: shows the chooser and returns the chosen folder (""→null when cancelled). */
    private val pickFolder: suspend (isVideo: Boolean) -> String? = { null },
    /**
     * Platform mover behind the folder-change dialog's move checkbox: relocates what the
     * finalizer wrote under [from] into [to] (both raw setting values, "" = built-in
     * default). Defaults to a no-op so tests can drive the VM standalone.
     */
    private val moveDownloads: suspend (isVideo: Boolean, from: String, to: String) -> Result<MoveOutcome> =
        { _, _, _ -> Result.success(MoveOutcome(0, 0)) },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    val session: StateFlow<Session?> = sessionRepository.session
    val wifiOnly: StateFlow<Boolean> = settings.wifiOnly
    val mirror: StateFlow<String> = settings.mirror
    val concurrentDownloads: StateFlow<Int> = settings.concurrentDownloads
    val themeMode: StateFlow<ThemeMode> = settings.themeMode
    val language: StateFlow<AppLanguage> = settings.language
    val musicFolder: StateFlow<String> = settings.musicFolder
    val videoFolder: StateFlow<String> = settings.videoFolder
    val musicFolderDefaultLabel: String get() = settings.musicFolderDefaultLabel
    val videoFolderDefaultLabel: String get() = settings.videoFolderDefaultLabel

    private val _validating = MutableStateFlow(false)
    val validating: StateFlow<Boolean> = _validating.asStateFlow()

    /** Outcome of the last validation ([ValidationOutcome.Idle] = nothing to show). */
    private val _validationStatus = MutableStateFlow<ValidationOutcome>(ValidationOutcome.Idle)
    val validationStatus: StateFlow<ValidationOutcome> = _validationStatus.asStateFlow()

    fun setWifiOnly(enabled: Boolean) = settings.setWifiOnly(enabled)

    fun setConcurrentDownloads(count: Int) = settings.setConcurrentDownloads(count)

    fun setThemeMode(mode: ThemeMode) = settings.setThemeMode(mode)

    fun setLanguage(language: AppLanguage) = settings.setLanguage(language)

    /**
     * Persist an edited mirror URL (the screen commits via its "Apply" button). Blank =
     * default (audit C9: the field used to refuse blank input, so the mirror could never
     * be reset from the UI) — an emptied field explicitly restores [SettingKeys.DEFAULT_MIRROR].
     */
    fun applyMirror(url: String) {
        settings.setMirror(url.trim().ifBlank { SettingKeys.DEFAULT_MIRROR })
    }

    /**
     * Parked folder change (Settings ▸ Storage) awaiting the confirm dialog; null = none.
     * Pick/reset park a change, the dialog's confirm applies it (+ optional move).
     */
    private val _pendingFolderChange = MutableStateFlow<FolderChange?>(null)
    val pendingFolderChange: StateFlow<FolderChange?> = _pendingFolderChange.asStateFlow()

    /** Last move outcome (banner); null = nothing to show. Dismiss via [consumeStorageMessage]. */
    private val _storageMessage = MutableStateFlow<StorageMessage?>(null)
    val storageMessage: StateFlow<StorageMessage?> = _storageMessage.asStateFlow()

    fun consumeStorageMessage() {
        _storageMessage.value = null
    }

    /** Opens the platform folder picker; the pick parks a [FolderChange] for the dialog. */
    fun pickMusicFolder() {
        scope.launch {
            val picked = pickFolder(false) ?: return@launch
            val old = settings.musicFolder.value
            if (picked == old) return@launch
            _pendingFolderChange.value = FolderChange(isVideo = false, from = old, to = picked)
        }
    }

    /** Opens the platform folder picker; the pick parks a [FolderChange] for the dialog. */
    fun pickVideoFolder() {
        scope.launch {
            val picked = pickFolder(true) ?: return@launch
            val old = settings.videoFolder.value
            if (picked == old) return@launch
            _pendingFolderChange.value = FolderChange(isVideo = true, from = old, to = picked)
        }
    }

    /** Parks a reset-to-default music folder change for the confirm dialog. */
    fun resetMusicFolder() {
        val old = settings.musicFolder.value
        if (old.isBlank()) return
        _pendingFolderChange.value = FolderChange(isVideo = false, from = old, to = "")
    }

    /** Parks a reset-to-default video folder change for the confirm dialog. */
    fun resetVideoFolder() {
        val old = settings.videoFolder.value
        if (old.isBlank()) return
        _pendingFolderChange.value = FolderChange(isVideo = true, from = old, to = "")
    }

    /** Drops the parked change — the dialog's Cancel path. */
    fun cancelFolderChange() {
        _pendingFolderChange.value = null
    }

    /**
     * Applies a parked folder change: persists [FolderChange.to] ("" = back to the built-in
     * default), then — with [moveFiles] ticked — relocates what the finalizer wrote under
     * [FolderChange.from] via the platform mover; the outcome becomes the storage banner.
     */
    fun confirmFolderChange(change: FolderChange, moveFiles: Boolean) {
        _pendingFolderChange.value = null
        if (change.isVideo) settings.setVideoFolder(change.to) else settings.setMusicFolder(change.to)
        if (!moveFiles) return
        scope.launch {
            moveDownloads(change.isVideo, change.from, change.to).fold(
                onSuccess = { outcome ->
                    _storageMessage.value = StorageMessage.MovedFiles(outcome.moved, outcome.skipped)
                },
                onFailure = { e ->
                    _storageMessage.value = StorageMessage.MoveFailed(e.message ?: e::class.simpleName)
                },
            )
        }
    }

    fun logOut() {
        sessionRepository.clear()
        _validationStatus.value = ValidationOutcome.Idle
    }

    /**
     * "Manual import (advanced)" (plan Task 9): save a Cookie header + User-Agent copied
     * from desktop devtools, then run the same validation as the "Validate" button.
     */
    fun importSession(cookieHeader: String, userAgent: String) {
        if (cookieHeader.isBlank()) {
            _validationStatus.value = ValidationOutcome.CookieHeaderEmpty
            return
        }
        sessionRepository.save(cookieHeader.trim(), userAgent.trim())
        validate()
    }

    /** "Validate" button (plan Task 9): one test search through the tracker client. */
    fun validate() {
        if (_validating.value) return
        _validating.value = true
        _validationStatus.value = ValidationOutcome.Idle
        scope.launch {
            validateSession().fold(
                onSuccess = { _validationStatus.value = ValidationOutcome.Ok },
                onFailure = { e ->
                    _validationStatus.value =
                        ValidationOutcome.Failed(e.message ?: e::class.simpleName)
                },
            )
            _validating.value = false
        }
    }
}
