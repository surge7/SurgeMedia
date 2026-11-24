package com.surgemusic.app.ui.settings

import com.surgemusic.app.AppLanguage
import com.surgemusic.app.ThemeMode
import com.surgemusic.app.session.InMemorySessionRepository
import com.surgemusic.app.settings.AppSettings
import com.surgemusic.app.settings.SettingKeys
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The [SettingsViewModel] mirror flow (first VM-level coverage — quality pass E3):
 * [applyMirror] stores a trimmed URL, and a blank field stores the rutracker default
 * ([SettingKeys.DEFAULT_MIRROR]) — the C9 reset, where the field used to refuse blank
 * input so the mirror could never be reset from the UI.
 *
 * The screen's Apply-enabled state is NOT exposed from the view model: it is derived
 * locally in the screen's `MirrorField` (`enabled = text.trim() != committed.trim()`).
 * Per the E3 brief the tests therefore assert the persisted value only — applying an
 * unchanged mirror stores the identical value (a no-op commit), which is the
 * persisted-value half of "unchanged mirror leaves Apply disabled".
 *
 * Fakes only: an in-memory [AppSettings] and an [InMemorySessionRepository]; the
 * validation probe is never wired to anything real.
 */
class SettingsViewModelTest {

    /** In-memory settings store — the AppOverlayChromeTest FakeSettings shape. */
    private class InMemorySettings : AppSettings {
        override val wifiOnly = MutableStateFlow(false)
        override val mirror = MutableStateFlow(SettingKeys.DEFAULT_MIRROR)
        override val concurrentDownloads = MutableStateFlow(SettingKeys.DEFAULT_CONCURRENT_DOWNLOADS)
        override val themeMode = MutableStateFlow(ThemeMode.SYSTEM)
        override val language = MutableStateFlow(AppLanguage.SYSTEM)
        override val musicFolder = MutableStateFlow("")
        override val videoFolder = MutableStateFlow("")
        override val musicFolderDefaultLabel = "Music"
        override val videoFolderDefaultLabel = "Videos"
        override fun setWifiOnly(enabled: Boolean) {
            wifiOnly.value = enabled
        }

        override fun setMirror(url: String) {
            mirror.value = url
        }

        override fun setConcurrentDownloads(count: Int) {
            concurrentDownloads.value = count
        }

        override fun setThemeMode(mode: ThemeMode) {
            themeMode.value = mode
        }

        override fun setLanguage(language: AppLanguage) {
            this.language.value = language
        }

        override fun setMusicFolder(path: String) {
            musicFolder.value = path
        }

        override fun setVideoFolder(path: String) {
            videoFolder.value = path
        }
    }

    private fun vm(settings: AppSettings = InMemorySettings()) = SettingsViewModel(
        sessionRepository = InMemorySessionRepository(),
        settings = settings,
        validateSession = { Result.success(Unit) },
    )

    @Test
    fun applyMirrorStoresTheTrimmedUrl() {
        val settings = InMemorySettings()
        assertEquals(SettingKeys.DEFAULT_MIRROR, settings.mirror.value)
        val viewModel = vm(settings)

        viewModel.applyMirror("  https://mirror.example.org  ")

        assertEquals(
            "https://mirror.example.org",
            settings.mirror.value,
            "the committed mirror is trimmed — no whitespace rides into the tracker client",
        )
        assertEquals("https://mirror.example.org", viewModel.mirror.value, "the VM exposes the store's value")
    }

    @Test
    fun applyMirrorWithBlankFieldRestoresTheRutrackerDefault() {
        val settings = InMemorySettings()
        val viewModel = vm(settings)
        viewModel.applyMirror("https://mirror.example.org")
        assertEquals("https://mirror.example.org", settings.mirror.value)

        viewModel.applyMirror("   ") // the C9 reset: blank must not be refused

        assertEquals(
            SettingKeys.DEFAULT_MIRROR,
            settings.mirror.value,
            "a blank field stores the rutracker default (SettingKeys.DEFAULT_MIRROR)",
        )
    }

    @Test
    fun applyingAnUnchangedMirrorPersistsTheIdenticalValue() {
        // The Apply-enabled rule ("disabled while unchanged") is screen-local in
        // MirrorField and not exposed on the VM, so per the brief this asserts the
        // persisted value: committing the committed value stores it unchanged.
        val settings = InMemorySettings()
        val viewModel = vm(settings)

        viewModel.applyMirror(SettingKeys.DEFAULT_MIRROR)

        assertEquals(
            SettingKeys.DEFAULT_MIRROR,
            settings.mirror.value,
            "committing the committed mirror is a persisted no-op",
        )
    }
}
