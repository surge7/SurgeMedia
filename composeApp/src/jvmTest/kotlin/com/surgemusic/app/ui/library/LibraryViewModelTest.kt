package com.surgemusic.app.ui.library

import com.surgemusic.app.downloads.DownloadedLibrary
import com.surgemusic.app.downloads.DownloadedRelease
import com.surgemusic.app.ui.render.awaitUntil
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred

/**
 * The [LibraryViewModel] wrapper logic (first VM-level coverage — quality pass E3): the
 * refresh in-flight guard the D7c work relies on (two concurrent `refresh()` calls
 * collapse to ONE `list()` call, gated by a [CompletableDeferred] inside the fake),
 * the library result exposed through `releases`, and the delete flows producing exactly
 * the [LibraryMessage]s the screen renders.
 *
 * The view model launches on `Dispatchers.Main` — a real dispatcher on this classpath,
 * with no injection seam (same as the render harness) — so completions land
 * asynchronously and the tests poll with [awaitUntil]. Fakes only: no `~/.surgemusic`,
 * no network.
 */
class LibraryViewModelTest {

    /**
     * Scriptable [DownloadedLibrary]: the [list] call is counted (the refresh guard's
     * observable) and can be gated so a refresh is held in flight until the test
     * releases it; delete outcomes are scripted.
     */
    private class FakeLibrary(
        private val listResult: Result<List<DownloadedRelease>> = Result.success(emptyList()),
        private val deleteResult: Result<Int> = Result.success(0),
        private val deleteAllResult: Result<Int> = Result.success(0),
        private val listGate: CompletableDeferred<Unit>? = null,
    ) : DownloadedLibrary {
        var listCalls = 0
            private set

        override suspend fun list(): Result<List<DownloadedRelease>> {
            listCalls++
            listGate?.await()
            return listResult
        }

        override suspend fun delete(release: DownloadedRelease): Result<Int> = deleteResult
        override suspend fun deleteAll(): Result<Int> = deleteAllResult
    }

    private fun release(title: String) = DownloadedRelease(
        rootId = "music",
        title = title,
        locationLabel = "Music",
        kindLabel = "Music",
        filesCount = 2,
        totalBytes = 1_000,
    )

    // --- refresh: result exposure and the in-flight guard ---------------------------------

    @Test
    fun refreshExposesTheLibraryResultAndClearsLoading() {
        val library = FakeLibrary(listResult = Result.success(listOf(release("Pink Floyd — WYWH"))))
        val vm = LibraryViewModel(library)

        vm.refresh()

        awaitUntil("refresh never exposed the library result") {
            vm.releases.value == listOf(release("Pink Floyd — WYWH"))
        }
        assertFalse(vm.loading.value, "a settled refresh must not stay in loading")
    }

    @Test
    fun concurrentRefreshesCollapseToOneListCall() {
        val gate = CompletableDeferred<Unit>()
        val library = FakeLibrary(
            listResult = Result.success(listOf(release("Кино — Последний концерт"))),
            listGate = gate,
        )
        val vm = LibraryViewModel(library)

        vm.refresh() // runs until the gated list() suspends
        awaitUntil("the first refresh never entered list()") {
            vm.loading.value && library.listCalls == 1
        }

        vm.refresh() // in-flight: must return immediately without a second list()

        gate.complete(Unit)
        awaitUntil("the gated refresh never settled") {
            !vm.loading.value && vm.releases.value.isNotEmpty()
        }
        assertEquals(
            1,
            library.listCalls,
            "a refresh while one is in flight must collapse — the D7c trigger depends on it",
        )
        assertFalse(vm.loading.value)
    }

    @Test
    fun refreshFailureBannersRefreshFailedAndKeepsReleasesEmpty() {
        val library = FakeLibrary(listResult = Result.failure(IOException("read failed")))
        val vm = LibraryViewModel(library)

        vm.refresh()

        awaitUntil("the RefreshFailed banner never appeared") { vm.message.value != null }
        val message = assertIs<LibraryMessage.RefreshFailed>(vm.message.value)
        assertEquals("read failed", message.detail, "the banner carries the raw failure detail")
        assertEquals(emptyList(), vm.releases.value)
        assertFalse(vm.loading.value)

        vm.consumeMessage()
        assertNull(vm.message.value, "consumeMessage clears the banner")
    }

    // --- delete flows: the messages the screen renders -------------------------------------

    @Test
    fun deleteBannersDeletedReleaseAndRelistsTheLibrary() {
        val library = FakeLibrary(
            listResult = Result.success(listOf(release("Pink Floyd — WYWH"))),
            deleteResult = Result.success(4),
        )
        val vm = LibraryViewModel(library)
        vm.refresh()
        awaitUntil("the initial refresh never settled") { vm.releases.value.isNotEmpty() }

        vm.delete(release("Pink Floyd — WYWH"))

        awaitUntil("the DeletedRelease banner never appeared") { vm.message.value != null }
        val message = assertIs<LibraryMessage.DeletedRelease>(vm.message.value)
        assertEquals(4, message.count, "the deleted-file count reaches the banner")
        assertEquals("Pink Floyd — WYWH", message.title, "the banner names the deleted release")
        assertEquals(
            2,
            library.listCalls,
            "delete re-reads the library afterwards so the list reflects reality",
        )
    }

    @Test
    fun deleteFailureBannersDeleteFailed() {
        val library = FakeLibrary(deleteResult = Result.failure(IOException("permission denied")))
        val vm = LibraryViewModel(library)

        vm.delete(release("Pink Floyd — WYWH"))

        awaitUntil("the DeleteFailed banner never appeared") { vm.message.value != null }
        val message = assertIs<LibraryMessage.DeleteFailed>(vm.message.value)
        assertEquals("permission denied", message.detail)
    }

    @Test
    fun deleteAllBannersDeletedFilesWithTheCount() {
        val library = FakeLibrary(deleteAllResult = Result.success(9))
        val vm = LibraryViewModel(library)

        vm.deleteAll()

        awaitUntil("the DeletedFiles banner never appeared") { vm.message.value != null }
        val message = assertIs<LibraryMessage.DeletedFiles>(vm.message.value)
        assertEquals(9, message.count)
    }

    // --- open: the platform reveal failure banner ------------------------------------------

    @Test
    fun openFailureBannersOpenFolderFailed() {
        val library = FakeLibrary()
        val vm = LibraryViewModel(library) { Result.failure(IOException("no file manager")) }

        vm.open(release("Pink Floyd — WYWH"))

        awaitUntil("the OpenFolderFailed banner never appeared") { vm.message.value != null }
        val message = assertIs<LibraryMessage.OpenFolderFailed>(vm.message.value)
        assertEquals("no file manager", message.detail)
    }
}
