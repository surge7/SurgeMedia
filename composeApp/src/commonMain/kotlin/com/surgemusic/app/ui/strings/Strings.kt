package com.surgemusic.app.ui.strings

import androidx.compose.runtime.staticCompositionLocalOf
import com.surgemusic.app.AppLanguage

/**
 * Every user-visible string in the app, one member per text (plain `val` when
 * parameter-free, `fun` where interpolation is needed). Implemented twice —
 * [EnStrings] (the historical English text, verbatim) and [RuStrings] (Russian per the
 * project glossary) — and resolved per the Settings ▸ Appearance language option.
 * Log messages, debug-only strings and the CLI stay English and are not members here.
 */
interface AppStrings {

    // Tabs & shell
    val tabSearch: String
    val tabDownloads: String
    val tabDownloaded: String
    val tabSettings: String

    // Download snackbar (App shell)
    val addedToDownloads: String
    fun downloadFailed(error: String): String
    val actionRetry: String

    // Search
    val searchFieldLabel: String
    val searchButton: String
    val searchIdleHint: String
    fun noResults(query: String): String
    val loadMore: String
    fun searchFailed(message: String): String
    val logIn: String
    val loginHeroTitle: String
    val loginHeroBody: String
    val loadingMore: String
    fun loadMoreFailed(message: String): String
    val clearFilter: String

    /** Shown when the filter hides every loaded result: [loaded] is how many rows are held. */
    fun filterHidesAll(loaded: Int): String

    // Search B2/B4/B5 additions
    val clearQuery: String

    /** B4: the client-side sort reorders only the pages loaded so far — the UI says so. */
    val sortScopeHint: String

    /** Result count line above the list: [count] rows shown (no filter active). */
    fun resultCount(count: Int): String

    /** Result count line while a filter is active: [visible] of [loaded] loaded rows shown. */
    fun resultCountFiltered(visible: Int, loaded: Int): String

    /** Accessible description of a result row's meta line (forum, size, seeds/leechs, date). */
    fun rowMetaDescription(forum: String, size: String, seeds: Int, leechs: Int, date: String): String

    /** Search-row mark for a topic already in the download queue. */
    val inDownloads: String

    /** Search-row mark for a topic whose download is finished. */
    val alreadyDownloaded: String

    // Sort bar
    val sortByLabel: String
    val sortByRelevance: String
    val sortBySeeds: String
    val sortBySize: String
    val sortByDate: String
    val sortByTitle: String

    // Filter bar (search results)
    val filterLabel: String
    val filterAll: String
    val filterAudio: String
    val filterVideo: String
    val filterBooks: String
    val filterAny: String
    val filterLossless: String
    val filterLossy: String

    // Details
    val detailsTitle: String
    val detailForum: String
    val detailSize: String
    val detailFormat: String
    val detailSeedsLeechs: String
    val detailDate: String
    val detailTopicId: String
    val lastAttemptFailed: String
    val fetchingTorrent: String
    val fetchingLabel: String
    val addedOpenDownloads: String
    val download: String
    val detailsPlaceholderTitle: String
    val detailsPlaceholderBody: String

    // Downloads
    val stateQueued: String
    val stateDownloading: String
    val statePaused: String
    val stateFinalizing: String
    val stateDone: String
    val stateFailed: String
    val stateCancelled: String
    val pause: String
    val resume: String
    val cancel: String
    val remove: String
    val deleteFiles: String
    val deleteAllFiles: String
    val clearHistory: String
    val emptyDownloads: String
    val confirmDeleteItemFiles: String
    val confirmDeleteAllFiles: String
    fun speedPerSecond(bytes: String): String
    fun peersCount(n: Int): String
    fun deletedFiles(n: Int): String
    fun deleteFailed(detail: String?): String

    // Downloads ▸ structured finalize outcome (audit C8): the [FinalizeOutcome] wire data
    // is decoded by the screen and rendered through these; destination labels and per-file
    // causes stay raw (paths and platform messages are locale-neutral data).
    fun finalizedFiles(count: Int, destinations: String): String

    /** Parenthesized rename detail of a finalize note, e.g. "(renamed: 2)". */
    fun finalizeRenamed(count: Int): String

    /** Parenthesized skip detail of a finalize note; [details] are the raw per-file causes. */
    fun finalizeSkipped(details: String): String

    /** Finalize failure: no media file could be moved into the library. */
    fun finalizeNoFilesFailed(details: String?): String

    /** Finalize failure: an unexpected platform error aborted the round. */
    fun finalizeFailed(details: String?): String

    /** Engine failure line carrying a torrent error code; [message] stays the raw libtorrent text. */
    fun torrentErrorCode(code: Int, message: String): String

    // Downloads ▸ header actions and active/history sections (audit C8)
    val pauseAll: String
    val downloadsActiveHeader: String
    val downloadsHistoryHeader: String
    val confirmClearHistory: String

    /** Confirm button of the Clear-history dialog (not a file delete). */
    val clear: String

    // Downloads ▸ progress details (audit C8)
    fun downloadProgress(percent: Int): String
    val etaUnderMinute: String
    fun etaMinutes(minutes: Int): String
    fun etaHours(hours: Int): String

    // Downloaded library
    val libraryHeader: String
    val refresh: String
    val deleteAll: String
    val delete: String
    val emptyLibrary: String
    val libraryMusic: String
    val libraryMovies: String
    fun fileCount(n: Int): String
    fun confirmDeleteRelease(title: String, files: Int, size: String): String
    val confirmDeleteAllLibrary: String
    fun deletedFilesFor(n: Int, title: String): String
    fun libraryReadFailed(detail: String?): String
    val openFolder: String
    fun openFolderFailed(detail: String?): String

    // Media format chips
    val kindAudio: String
    val kindVideo: String
    val kindBook: String

    /** Kind word when the topic's format could not be parsed (details Format row). */
    val kindUnknown: String

    // Settings
    val sessionHeader: String
    val notLoggedIn: String
    fun loggedInAt(timestamp: String): String
    val logOut: String
    val validate: String

    /** Body of the log-out confirmation dialog (audit C9: log out used to act unconfirmed). */
    val confirmLogOut: String

    /** State description of an expandable disclosure row that is currently open. */
    val disclosureExpanded: String

    /** State description of an expandable disclosure row that is currently closed. */
    val disclosureCollapsed: String

    val validationOk: String
    fun sessionCheckFailed(detail: String): String
    val importFailedEmptyCookie: String
    val appearanceHeader: String
    val themeCaption: String
    val themeSystem: String
    val themeLight: String
    val themeDark: String
    val languageCaption: String
    val languageSystem: String
    val languageEnglish: String
    val languageRussian: String
    val manualImportHeader: String
    val manualImportBody: String

    /** One-line caption shown while the manual-import panel is collapsed (audit C9). */
    val manualImportCollapsedHint: String

    val cookieHeaderLabel: String
    val userAgentLabel: String
    val importButton: String
    val networkHeader: String

    /** The gate is on metered vs. unmetered connectivity — desktop Ethernet is unmetered. */
    val wifiOnlyLabel: String
    val mirrorUrlLabel: String

    /** Caption under the mirror field: blank restores the rutracker default (audit C9). */
    val mirrorDefaultHint: String

    val applyButton: String
    fun concurrentDownloads(n: Int): String
    val aboutHeader: String
    fun aboutVersion(version: String): String
    val aboutBody: String

    // Storage (download destination folders)
    val storageHeader: String
    val storageCaption: String
    val musicFolderLabel: String
    val videoFolderLabel: String
    val changeFolder: String
    val resetFolder: String

    /** Body of the folder-change dialog: [path] is the new destination (or the default label on reset). */
    fun folderChangeBody(path: String): String

    /** Checkbox in the folder-change dialog: also move already-downloaded files. */
    val moveDownloadsCheckbox: String

    /** Storage banner after an optional move: files relocated vs. left in place (name collisions). */
    fun movedFiles(moved: Int, skipped: Int): String

    fun moveFailed(detail: String?): String

    /** Title of the desktop (AWT/Swing) folder chooser behind "Music folder ▸ Change". */
    val chooseMusicFolderTitle: String

    /** Title of the desktop (AWT/Swing) folder chooser behind "Video folder ▸ Change". */
    val chooseVideoFolderTitle: String

    // Torrent file chooser
    val chooseFilesTitle: String
    val addFilesTitle: String
    val addFiles: String
    val downloaded: String
    val selectAll: String
    val selectNone: String
    fun filesSummary(selected: Int, total: Int, selectedSize: String, totalSize: String): String

    // Quit confirmation (desktop window close with active downloads)
    val quitTitle: String
    val quitBody: String
    val quitAnyway: String

    // Permission rationales (Android, quality pass D6): the one-line explanation shown
    // through the shell's snackbar host at the moment the matching system dialog
    // launches — notifications with the first queued download, media reads on
    // Downloaded-tab entry.
    val permissionNotificationsRationale: String
    val permissionMediaRationale: String

    // Desktop finished-download notification (quality pass D7a): the tray balloon shown
    // once per completed download while the window is not focused.
    val notifyDownloadDoneTitle: String
    fun notifyDownloadDoneBody(title: String): String

    // Login overlays
    val signInTitle: String
    val saveSession: String
    val desktopLoginBody: String
    val signInViaBrowser: String
    val signInBrowserWaiting: String
    val signInBrowserValidating: String
    val signInBrowserClosed: String
    val signInBrowserNotFound: String
    fun signInBrowserLaunchFailed(detail: String): String
    val signInChallengeLoopHint: String
    val unknownError: String

    // Accessibility (icon content descriptions)
    val back: String
    val close: String

    /** State description on the tap-to-dismiss result banner: what activating it does. */
    val bannerDismissHint: String
}

/** English strings — the historical app text, verbatim. */
object EnStrings : AppStrings {
    override val tabSearch = "Search"
    override val tabDownloads = "Downloads"
    override val tabDownloaded = "Downloaded"
    override val tabSettings = "Settings"

    override val addedToDownloads = "Added to Downloads."
    override fun downloadFailed(error: String) = "Download failed: $error"
    override val actionRetry = "Retry"

    override val searchFieldLabel = "Search rutracker"
    override val searchButton = "Search"
    override val searchIdleHint = "Search rutracker — movies, video, music, books and more."
    override fun noResults(query: String) = "No results for \"$query\"."
    override val loadMore = "Load more"
    override fun searchFailed(message: String) = "Search failed: $message"
    override val logIn = "Log in"
    override val loginHeroTitle = "Log in to rutracker"
    override val loginHeroBody =
        "Searching and downloading need a rutracker session. Log in once in the in-app browser."
    override val loadingMore = "Loading more…"
    override fun loadMoreFailed(message: String) = "Could not load more: $message"
    override val clearFilter = "Clear filter"
    override fun filterHidesAll(loaded: Int) =
        "No loaded result matches the filter — 0 of $loaded shown."

    override val clearQuery = "Clear search"
    override val sortScopeHint = "Sorting covers the results loaded so far."
    override fun resultCount(count: Int) = if (count == 1) "1 result" else "$count results"
    override fun resultCountFiltered(visible: Int, loaded: Int) =
        "Showing $visible of $loaded results"
    override fun rowMetaDescription(forum: String, size: String, seeds: Int, leechs: Int, date: String) =
        "$forum, $size, $seeds seeds, $leechs leechs, $date"
    override val inDownloads = "In downloads"
    override val alreadyDownloaded = "Downloaded"

    override val sortByLabel = "SORT"
    override val sortByRelevance = "Relevance"
    override val sortBySeeds = "Seeds"
    override val sortBySize = "Size"
    override val sortByDate = "Date"
    override val sortByTitle = "Title"

    override val filterLabel = "FILTER"
    override val filterAll = "All"
    override val filterAudio = "Audio"
    override val filterVideo = "Video"
    override val filterBooks = "Books"
    override val filterAny = "Any"
    override val filterLossless = "Lossless"
    override val filterLossy = "Lossy"

    override val detailsTitle = "Details"
    override val detailForum = "Forum"
    override val detailSize = "Size"
    override val detailFormat = "Format"
    override val detailSeedsLeechs = "Seeds / Leechs"
    override val detailDate = "Date"
    override val detailTopicId = "Topic ID"
    override val lastAttemptFailed = "Last attempt failed"
    override val fetchingTorrent = "Fetching torrent…"
    override val fetchingLabel = "FETCHING"
    override val addedOpenDownloads = "Added — open Downloads"
    override val download = "Download"
    override val detailsPlaceholderTitle = "No topic selected"
    override val detailsPlaceholderBody = "Pick a result from the list to preview its details and download."

    override val stateQueued = "Queued"
    override val stateDownloading = "Downloading"
    override val statePaused = "Paused"
    override val stateFinalizing = "Finalizing"
    override val stateDone = "Done"
    override val stateFailed = "Failed"
    override val stateCancelled = "Cancelled"
    override val pause = "Pause"
    override val resume = "Resume"
    override val cancel = "Cancel"
    override val remove = "Remove"
    override val deleteFiles = "Delete files"
    override val deleteAllFiles = "Delete all files"
    override val clearHistory = "Clear history"
    override val emptyDownloads = "No downloads yet — find a movie, album or show"
    override val confirmDeleteItemFiles = "Delete the downloaded files for this item from your device?"
    override val confirmDeleteAllFiles = "Delete ALL files Surge Media downloaded? This cannot be undone."
    override fun speedPerSecond(bytes: String) = "$bytes/s"
    override fun peersCount(n: Int) = "$n peers"
    override fun deletedFiles(n: Int) = "Deleted $n file(s)"
    override fun deleteFailed(detail: String?) = "Delete failed: ${detail ?: unknownError}"
    override fun finalizedFiles(count: Int, destinations: String) = "$count file(s) → $destinations"
    override fun finalizeRenamed(count: Int) = "(renamed: $count)"
    override fun finalizeSkipped(details: String) = "(skipped: $details)"
    override fun finalizeNoFilesFailed(details: String?) =
        "Could not move the files into the library" + (details?.let { ": $it" } ?: "")
    override fun finalizeFailed(details: String?) =
        "Could not finalize the download" + (details?.let { ": $it" } ?: "")
    override fun torrentErrorCode(code: Int, message: String) = "Torrent error $code: $message"
    override val pauseAll = "Pause all"
    override val downloadsActiveHeader = "Active"
    override val downloadsHistoryHeader = "History"
    override val confirmClearHistory =
        "Remove finished downloads from the history? Downloaded files stay in your library."
    override val clear = "Clear"
    override fun downloadProgress(percent: Int) = "$percent%"
    override val etaUnderMinute = "less than a minute left"
    override fun etaMinutes(minutes: Int) = "≈ $minutes min left"
    override fun etaHours(hours: Int) = "≈ $hours h left"

    override val libraryHeader = "Downloaded"
    override val refresh = "Refresh"
    override val deleteAll = "Delete all"
    override val delete = "Delete"
    override val emptyLibrary = "Nothing downloaded yet — finished downloads land here"
    override val libraryMusic = "Music"
    override val libraryMovies = "Movies"
    override fun fileCount(n: Int) = "$n file(s)"
    override fun confirmDeleteRelease(title: String, files: Int, size: String) =
        "Delete \"$title\" (${fileCount(files)}, $size) from your device?"
    override val confirmDeleteAllLibrary = "Delete ALL downloaded files from every library? This cannot be undone."
    override fun deletedFilesFor(n: Int, title: String) = "${deletedFiles(n)} — $title"
    override fun libraryReadFailed(detail: String?) = "Could not read the library: ${detail ?: unknownError}"
    override val openFolder = "Open folder"
    override fun openFolderFailed(detail: String?) = "Could not open the folder: ${detail ?: unknownError}"

    override val kindAudio = "Audio"
    override val kindVideo = "Video"
    override val kindBook = "Book"
    override val kindUnknown = "Unknown"

    override val sessionHeader = "Session"
    override val notLoggedIn = "Not logged in"
    override fun loggedInAt(timestamp: String) = "Logged in (saved $timestamp)"
    override val logOut = "Log out"
    override val validate = "Validate"
    override val confirmLogOut = "Log out of rutracker? Searching and downloading will need a new login."
    override val disclosureExpanded = "Expanded"
    override val disclosureCollapsed = "Collapsed"
    override val validationOk = "Session OK — test search succeeded."
    override fun sessionCheckFailed(detail: String) = "Session check failed: $detail"
    override val importFailedEmptyCookie = "Import failed: the cookie header is empty."
    override val appearanceHeader = "Appearance"
    override val themeCaption = "Theme — System follows your device's dark-mode setting."
    override val themeSystem = "System"
    override val themeLight = "Light"
    override val themeDark = "Dark"
    override val languageCaption = "Language — App language. System follows your device setting."
    override val languageSystem = "System"
    override val languageEnglish = "English"
    override val languageRussian = "Русский"
    override val manualImportHeader = "Manual import (advanced)"
    override val manualImportBody =
        "Paste the raw Cookie header and User-Agent copied from a browser where you are " +
            "signed in (DevTools → Network → first request → Request Headers). " +
            "Both values must come from the same browser — cf_clearance is bound to the " +
            "User-Agent. Step-by-step guide for each browser: docs/LOGIN.md in the repository."
    override val manualImportCollapsedHint =
        "Advanced fallback — paste a Cookie header and User-Agent by hand."
    override val cookieHeaderLabel = "Cookie header"
    override val userAgentLabel = "User-Agent"
    override val importButton = "Import"
    override val networkHeader = "Network"
    override val wifiOnlyLabel = "Download on unmetered networks only (Wi-Fi, Ethernet)"
    override val mirrorUrlLabel = "Mirror URL"
    override val mirrorDefaultHint =
        "Any URL is accepted — clear the field to restore the rutracker.org default."
    override val applyButton = "Apply"
    override fun concurrentDownloads(n: Int) = "Concurrent downloads: $n"
    override val aboutHeader = "About"
    override fun aboutVersion(version: String) = "Surge Media $version"
    override val aboutBody = "Movies, video and music, straight from rutracker to your library."

    override val storageHeader = "Storage"
    override val storageCaption = "Where finished downloads are saved. Music and video can go to separate folders."
    override val musicFolderLabel = "Music folder"
    override val videoFolderLabel = "Video folder"
    override val changeFolder = "Change"
    override val resetFolder = "Reset"
    override fun folderChangeBody(path: String) = "New downloads will be saved to:\n$path"
    override val moveDownloadsCheckbox = "Move downloaded files to the new folder"
    override fun movedFiles(moved: Int, skipped: Int) =
        "Moved $moved file(s) to the new folder" + if (skipped > 0) " — skipped $skipped already there" else ""
    override fun moveFailed(detail: String?) = "Could not move the files: ${detail ?: unknownError}"

    override val chooseMusicFolderTitle = "Choose music folder"
    override val chooseVideoFolderTitle = "Choose video folder"

    override val chooseFilesTitle = "Choose files to download"
    override val addFilesTitle = "Add more files to download"
    override val addFiles = "Add files"
    override val downloaded = "Downloaded"
    override val selectAll = "Select all"
    override val selectNone = "None"
    override fun filesSummary(selected: Int, total: Int, selectedSize: String, totalSize: String) =
        "$selected of $total files · $selectedSize of $totalSize"

    override val quitTitle = "Quit Surge Media?"
    override val quitBody =
        "Downloads are still in progress. Quitting stops them — the queue is saved and " +
            "resumes on the next launch."
    override val quitAnyway = "Quit anyway"

    override val permissionNotificationsRationale =
        "Surge Media will notify you when a download finishes — allow notifications in the prompt."
    override val permissionMediaRationale =
        "The Downloaded tab lists finished downloads from the device libraries — allow access in the prompt."

    override val notifyDownloadDoneTitle = "Download finished"
    override fun notifyDownloadDoneBody(title: String) = "\"$title\" has finished downloading."

    override val signInTitle = "Sign in"
    override val saveSession = "Save session"
    override val desktopLoginBody =
        "Click the button and a Chrome, Edge or Yandex Browser window opens on the " +
            "tracker's login page — sign in there and the session returns to the app " +
            "automatically. With Safari or Firefox, use manual import below (docs/LOGIN.md)."
    override val signInViaBrowser = "Sign in via browser"
    override val signInBrowserWaiting =
        "Browser window open — sign in there. This dialog closes itself when done."
    override val signInBrowserValidating = "Session captured — validating…"
    override val signInBrowserClosed =
        "The browser window was closed before login finished."
    override val signInBrowserNotFound =
        "No Chromium-based browser found (Chrome, Edge, Yandex Browser). " +
            "Use manual import below."
    override fun signInBrowserLaunchFailed(detail: String) =
        "Couldn't launch the browser: $detail"
    override val signInChallengeLoopHint =
        "The Cloudflare check keeps repeating. Close the browser window and press " +
            "“Sign in via browser” again — the profile is kept between attempts, so the " +
            "retry usually passes. Or paste the Cookie header manually below."
    override val unknownError = "unknown error"

    override val back = "Back"
    override val close = "Close"
    override val bannerDismissHint = "Double-tap to dismiss"
}

/**
 * Russian strings — glossary terms verbatim, the rest natural informal-polite Russian
 * (no ты-forms), «ё» where natural, «…» quotes without inner padding.
 */
object RuStrings : AppStrings {
    override val tabSearch = "Поиск"
    override val tabDownloads = "Загрузки"
    override val tabDownloaded = "Скачанное"
    override val tabSettings = "Настройки"

    override val addedToDownloads = "Добавлено в загрузки."
    override fun downloadFailed(error: String) = "Не удалось скачать: $error"
    override val actionRetry = "Повторить"

    override val searchFieldLabel = "Поиск по rutracker"
    override val searchButton = "Поиск"
    override val searchIdleHint = "Поиск по rutracker — фильмы, видео, музыка, книги и другое."
    override fun noResults(query: String) = "Ничего не найдено по запросу «$query»."
    override val loadMore = "Показать ещё"
    override fun searchFailed(message: String) = "Ошибка поиска: $message"
    override val logIn = "Войти"
    override val loginHeroTitle = "Войти в rutracker"
    override val loginHeroBody =
        "Для поиска и скачивания нужна сессия rutracker. Войдите один раз во встроенном браузере."
    override val loadingMore = "Загружаем ещё…"
    override fun loadMoreFailed(message: String) = "Не удалось загрузить ещё: $message"
    override val clearFilter = "Сбросить фильтр"
    override fun filterHidesAll(loaded: Int) =
        "Фильтру не соответствует ни один загруженный результат — показано 0 из $loaded."

    override val clearQuery = "Очистить поиск"
    override val sortScopeHint = "Сортировка охватывает только уже загруженные результаты."
    override fun resultCount(count: Int) =
        "$count " + ruPlural(count, "результат", "результата", "результатов")
    override fun resultCountFiltered(visible: Int, loaded: Int) =
        "Показано $visible из $loaded " + ruPlural(loaded, "результата", "результатов", "результатов")
    override fun rowMetaDescription(forum: String, size: String, seeds: Int, leechs: Int, date: String) =
        "$forum, $size, раздачи: $seeds, личи: $leechs, $date"
    override val inDownloads = "В загрузках"
    override val alreadyDownloaded = "Скачано"

    override val sortByLabel = "Сортировка"
    override val sortByRelevance = "По релевантности"
    override val sortBySeeds = "Раздачи"
    override val sortBySize = "Размер"
    override val sortByDate = "Дата"
    override val sortByTitle = "Название"

    override val filterLabel = "Фильтр"
    override val filterAll = "Все"
    override val filterAudio = "Аудио"
    override val filterVideo = "Видео"
    override val filterBooks = "Книги"
    override val filterAny = "Любое"
    override val filterLossless = "Lossless"
    override val filterLossy = "Lossy"

    override val detailsTitle = "Подробнее"
    override val detailForum = "Раздел"
    override val detailSize = "Размер"
    override val detailFormat = "Формат"
    override val detailSeedsLeechs = "Раздачи / Личи"
    override val detailDate = "Дата"
    override val detailTopicId = "ID темы"
    override val lastAttemptFailed = "Последняя попытка не удалась"
    override val fetchingTorrent = "Получение торрент-файла…"
    override val fetchingLabel = "Поиск…"
    override val addedOpenDownloads = "Добавлено — открыть загрузки"
    override val download = "Скачать"
    override val detailsPlaceholderTitle = "Тема не выбрана"
    override val detailsPlaceholderBody = "Выберите результат в списке, чтобы посмотреть подробности и скачать."

    override val stateQueued = "В очереди"
    override val stateDownloading = "Скачивается"
    override val statePaused = "На паузе"
    override val stateFinalizing = "Завершение"
    override val stateDone = "Готово"
    override val stateFailed = "Ошибка"
    override val stateCancelled = "Отменено"
    override val pause = "Пауза"
    override val resume = "Продолжить"
    override val cancel = "Отмена"
    override val remove = "Убрать"
    override val deleteFiles = "Удалить файлы"
    override val deleteAllFiles = "Удалить все файлы"
    override val clearHistory = "Очистить историю"
    override val emptyDownloads = "Пока нет загрузок — найдите фильм, альбом или сериал"
    override val confirmDeleteItemFiles = "Удалить скачанные файлы этого элемента с устройства?"
    override val confirmDeleteAllFiles = "Удалить ВСЕ файлы, скачанные Surge Media? Это действие нельзя отменить."
    override fun speedPerSecond(bytes: String) = "$bytes/с" // Cyrillic «с»: formatBytes units are already Cyrillic
    override fun peersCount(n: Int) = "$n " + ruPlural(n, "пир", "пира", "пиров")
    override fun deletedFiles(n: Int) =
        if (n % 10 == 1 && n % 100 != 11) "Удалён $n файл" else "Удалено $n " + ruPlural(n, "файл", "файла", "файлов")
    override fun deleteFailed(detail: String?) = "Не удалось удалить: ${detail ?: unknownError}"
    override fun finalizedFiles(count: Int, destinations: String) =
        "$count " + ruPlural(count, "файл", "файла", "файлов") + " → $destinations"
    override fun finalizeRenamed(count: Int) = "(переименовано: $count)"
    override fun finalizeSkipped(details: String) = "(пропущено: $details)"
    override fun finalizeNoFilesFailed(details: String?) =
        "Не удалось переместить файлы в библиотеку" + (details?.let { ": $it" } ?: "")
    override fun finalizeFailed(details: String?) =
        "Не удалось завершить загрузку" + (details?.let { ": $it" } ?: "")
    override fun torrentErrorCode(code: Int, message: String) = "Ошибка торрента $code: $message"
    override val pauseAll = "Приостановить все"
    override val downloadsActiveHeader = "Активные"
    override val downloadsHistoryHeader = "История"
    override val confirmClearHistory =
        "Убрать завершённые загрузки из истории? Скачанные файлы останутся в библиотеке."
    override val clear = "Очистить"
    override fun downloadProgress(percent: Int) = "$percent%"
    override val etaUnderMinute = "осталось меньше минуты"
    override fun etaMinutes(minutes: Int) = "осталось ≈ $minutes мин"
    override fun etaHours(hours: Int) = "осталось ≈ $hours ч"

    override val libraryHeader = "Скачанное"
    override val refresh = "Обновить"
    override val deleteAll = "Удалить все"
    override val delete = "Удалить"
    override val emptyLibrary = "Здесь пока пусто — завершённые загрузки появятся тут"
    override val libraryMusic = "Музыка"
    override val libraryMovies = "Фильмы"
    override fun fileCount(n: Int) = "$n " + ruPlural(n, "файл", "файла", "файлов")
    override fun confirmDeleteRelease(title: String, files: Int, size: String) =
        "Удалить «$title» (${fileCount(files)}, $size) с устройства?"
    override val confirmDeleteAllLibrary = "Удалить ВСЕ скачанные файлы из всех библиотек? Это действие нельзя отменить."
    override fun deletedFilesFor(n: Int, title: String) = "${deletedFiles(n)} — $title"
    override fun libraryReadFailed(detail: String?) = "Не удалось прочитать библиотеку: ${detail ?: unknownError}"
    override val openFolder = "Открыть папку"
    override fun openFolderFailed(detail: String?) = "Не удалось открыть папку: ${detail ?: unknownError}"

    override val kindAudio = "Аудио"
    override val kindVideo = "Видео"
    override val kindBook = "Книга"
    override val kindUnknown = "Неизвестно"

    override val sessionHeader = "Сессия"
    override val notLoggedIn = "Вход не выполнен"
    override fun loggedInAt(timestamp: String) = "Вход выполнен (сохранён $timestamp)"
    override val logOut = "Выйти"
    override val validate = "Проверить"
    override val confirmLogOut = "Выйти из rutracker? Для поиска и скачивания потребуется войти заново."
    override val disclosureExpanded = "Развёрнуто"
    override val disclosureCollapsed = "Свёрнуто"
    override val validationOk = "Сессия в порядке — пробный поиск прошёл успешно."
    override fun sessionCheckFailed(detail: String) = "Проверка сессии не удалась: $detail"
    override val importFailedEmptyCookie = "Импорт не удался: заголовок Cookie пуст."
    override val appearanceHeader = "Оформление"
    override val themeCaption = "Тема — «Системная» следует настройке тёмной темы устройства."
    override val themeSystem = "Системная"
    override val themeLight = "Светлая"
    override val themeDark = "Тёмная"
    override val languageCaption = "Язык интерфейса. «Системный» следует настройке устройства."
    override val languageSystem = "Системный"
    override val languageEnglish = "English"
    override val languageRussian = "Русский"
    override val manualImportHeader = "Ручной импорт (для опытных)"
    override val manualImportBody =
        "Вставьте заголовок Cookie и User-Agent, скопированные из браузера, где выполнен вход " +
            "(DevTools → Network → первый запрос → заголовки запроса). " +
            "Оба значения должны быть из одного и того же браузера: cf_clearance привязан " +
            "к User-Agent. Пошаговая инструкция для каждого браузера — docs/LOGIN.md в репозитории."
    override val manualImportCollapsedHint =
        "Запасной вариант для опытных — вставьте заголовок Cookie и User-Agent вручную."
    override val cookieHeaderLabel = "Заголовок Cookie"
    override val userAgentLabel = "User-Agent"
    override val importButton = "Импортировать"
    override val networkHeader = "Сеть"
    override val wifiOnlyLabel = "Скачивать только по сетям без лимита (Wi-Fi, Ethernet)"
    override val mirrorUrlLabel = "URL зеркала"
    override val mirrorDefaultHint =
        "Подойдёт любой адрес — очистите поле, чтобы вернуть стандартный rutracker.org."
    override val applyButton = "Применить"
    override fun concurrentDownloads(n: Int) = "Одновременные загрузки: $n"
    override val aboutHeader = "О приложении"
    override fun aboutVersion(version: String) = "Surge Media $version"
    override val aboutBody = "Фильмы, видео и музыка — прямо с rutracker в вашу библиотеку."

    override val storageHeader = "Хранилище"
    override val storageCaption = "Куда сохраняются завершённые загрузки. Музыку и видео можно разнести по разным папкам."
    override val musicFolderLabel = "Папка для музыки"
    override val videoFolderLabel = "Папка для видео"
    override val changeFolder = "Изменить"
    override val resetFolder = "Сбросить"
    override fun folderChangeBody(path: String) = "Новые загрузки будут сохраняться в:\n$path"
    override val moveDownloadsCheckbox = "Переместить скачанные файлы в новую папку"
    override fun movedFiles(moved: Int, skipped: Int) =
        "Перемещено $moved " + ruPlural(moved, "файл", "файла", "файлов") + " в новую папку" +
            if (skipped > 0) " — пропущено $skipped (уже есть в новой папке)" else ""
    override fun moveFailed(detail: String?) = "Не удалось переместить файлы: ${detail ?: unknownError}"

    override val chooseMusicFolderTitle = "Выберите папку для музыки"
    override val chooseVideoFolderTitle = "Выберите папку для видео"

    override val chooseFilesTitle = "Выберите файлы для загрузки"
    override val addFilesTitle = "Добавьте файлы к загрузке"
    override val addFiles = "Добавить файлы"
    override val downloaded = "Загружено"
    override val selectAll = "Выбрать все"
    override val selectNone = "Ничего"
    override fun filesSummary(selected: Int, total: Int, selectedSize: String, totalSize: String) =
        "$selected из $total файлов · $selectedSize из $totalSize"

    override val quitTitle = "Выйти из Surge Media?"
    override val quitBody =
        "Загрузки ещё идут. Если выйти, они остановятся — очередь сохранится и " +
            "продолжится при следующем запуске."
    override val quitAnyway = "Всё равно выйти"

    override val permissionNotificationsRationale =
        "Surge Media уведомит вас о завершении загрузки — разрешите уведомления в диалоге."
    override val permissionMediaRationale =
        "Вкладка «Скачанное» показывает скачанное из библиотек устройства — разрешите доступ в диалоге."

    override val notifyDownloadDoneTitle = "Загрузка завершена"
    override fun notifyDownloadDoneBody(title: String) = "Загрузка «$title» завершена."

    override val signInTitle = "Вход"
    override val saveSession = "Сохранить сессию"
    override val desktopLoginBody =
        "Нажмите кнопку — откроется окно Chrome, Edge или Яндекс Браузера со страницей " +
            "входа трекера. Войдите в нём, и сессия вернётся в приложение автоматически. " +
            "Если пользуетесь Safari или Firefox — ручной импорт ниже (docs/LOGIN.md)."
    override val signInViaBrowser = "Войти через браузер"
    override val signInBrowserWaiting =
        "Окно браузера открыто — войдите в нём. Этот диалог закроется сам."
    override val signInBrowserValidating = "Сессия получена — проверяем…"
    override val signInBrowserClosed =
        "Окно браузера закрылось до завершения входа."
    override val signInBrowserNotFound =
        "Не найден браузер на Chromium (Chrome, Edge, Яндекс Браузер). " +
            "Используйте ручной импорт ниже."
    override fun signInBrowserLaunchFailed(detail: String) =
        "Не удалось запустить браузер: $detail"
    override val signInChallengeLoopHint =
        "Проверка Cloudflare повторяется снова и снова. Закройте окно браузера и нажмите " +
            "„Войти через браузер“ ещё раз — профиль сохраняется между попытками, и повторная " +
            "обычно проходит. Или вставьте заголовок Cookie вручную ниже."
    override val unknownError = "неизвестная ошибка"

    override val back = "Назад"
    override val close = "Закрыть"
    override val bannerDismissHint = "Двойное нажатие — скрыть"
}

/** Russian plural form: один/два-четыре/пять-и-дальше, with 11–14 always «many». */
private fun ruPlural(n: Int, one: String, few: String, many: String): String = when {
    n % 10 == 1 && n % 100 != 11 -> one
    n % 10 in 2..4 && n % 100 !in 12..14 -> few
    else -> many
}

/** Active [AppStrings]; provided by `App` from the language setting. Defaults to English. */
val LocalStrings = staticCompositionLocalOf<AppStrings> { EnStrings }

/** Resolve the strings for a language preference; SYSTEM follows [systemIsRussian]. */
fun stringsFor(language: AppLanguage, systemIsRussian: Boolean): AppStrings = when (language) {
    AppLanguage.ENGLISH -> EnStrings
    AppLanguage.RUSSIAN -> RuStrings
    AppLanguage.SYSTEM -> if (systemIsRussian) RuStrings else EnStrings
}
