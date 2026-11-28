# Changelog

## Unreleased

- **Browser sign-in survives Cloudflare's tighter tracker guard**: the login flow
  harvested cookies while the browser sat on the login page — where Cloudflare runs no
  challenge — so the profile's stale `cf_clearance` went into the session and the app's
  first search failed with "Cloudflare-challenged; session cookies missing or expired"
  even though the browser login itself succeeded. The capture now steers the login
  browser through the tracker's search endpoint (the one Cloudflare actually guards) so
  the challenge is solved there and the clearance is fresh at harvest; localized
  challenge pages ("Один момент…") are recognized as challenges. Verified 2026-11-28
  against the live site.
- **Search no longer errors after a short result page**: rutracker serves 50 topics per
  page and rejects any other page offset ("Ошибочный запрос: недопустимый start"), so
  after any page with fewer than 50 results the load-more request was rejected and a
  parse error appeared under valid results (desktop and Android). Pagination now steps
  by the page size, a partial page ends the list, and the site's current "Не найдено"
  empty marker is recognized — a no-match search threw a parse error instead of showing
  an empty page. Verified 2026-11-28 against the live site.
- **A corrupt queue file no longer wipes partial downloads**: a truncated or otherwise
  unreadable `queue.json` (crash, full disk, version change) used to load as an empty
  queue and then sweep every staging directory as "orphaned" — deleting gigabytes of
  download progress. The corrupt file is now kept aside as `queue.json.corrupt-<timestamp>`
  and nothing under staging is touched when the store cannot be read.
- **Downloads can no longer get stuck at 100% forever**: the engine's completion/failure
  events were sent best-effort and could be silently dropped when the event buffer filled,
  leaving an item "downloading" with its slot held permanently. Terminal events are now
  delivered reliably even to a stalled listener.
- **One glitch no longer stops the whole download queue**: an exception in the event
  handler used to kill the queue's event processing for every item, and a finalize that
  threw (file-move code) crashed the app on Android while the item stayed stuck
  "finalizing". Failures are now contained per event: the item fails, the queue survives.
- **Background downloads keep their protection after a restart**: on Android the
  foreground service could stop itself while the saved queue was still being restored,
  leaving restored downloads running unprotected (and un-notified). The service now waits
  for the restore to finish before deciding.
- **No more notification churn**: the Android notification was rebuilt and reposted every
  progress tick (≈1/s per torrent); it now redraws only when its content actually changes,
  and an app open with an idle queue no longer flashes a start/stop service cycle.
- **The Wi-Fi gate and language watch survive a hung probe**: the desktop poll loops read
  subprocess output in a way that could block forever on one hung child, silently killing
  Wi-Fi-only enforcement or live language switching for the rest of the session; the
  timeout now bounds the whole call. (Probe cost measured for the record: ~27 ms per
  15 s cycle — activity-based probing deliberately not added.)
- **The tracker passkey never reaches logs**: announce URLs were printed with their query
  strings (the passkey lives there) and raw engine alerts went to stdout, which packaged
  desktop builds discard. Log lines are query-redacted, and a small logging seam now
  writes to `~/.surgemusic/logs/surgemusic.log` on desktop (logcat on Android) — send that
  file when reporting a problem.
- **Login honors the mirror setting on Android** too: the in-app login page was
  hard-coded to rutracker.org while search used the configured mirror; both now follow the
  same setting, so the session matches the host search actually queries.
- **Flaky connections no longer hard-fail a search or torrent fetch**: the tracker client
  now bounds connect/socket time and retries the idempotent fetches twice with backoff on
  I/O errors — auth/captcha answers are still never retried.
- **Paging no longer wipes your search results**: loading the next page used to reset the
  list and its scroll position, and a failed page load emptied it. New pages now append in
  place (results and scroll kept), a failed load shows an inline retry, and the next page
  auto-loads when you scroll to the end. Title classification moved off the UI thread, so
  filtering large result sets stays smooth.
- **Filters say so when they hide everything**: a format/quality filter matching none of
  the loaded results used to render a silently empty list — the screen now reports
  "0 of N shown" and offers a one-tap filter reset.
- **Sorting owns its scope**: the sort control now hints that it orders the results
  loaded so far, not the whole tracker.
- **Search rows are easier to scan**: rows are marked when their release is already in
  Downloads or Downloaded, the query field gained a clear button, a result count (and the
  filtered-visible count) sits above the list, and screen readers now speak seeds/leechs
  as part of a proper row description instead of bare numbers.
- **The light theme is readable again**: low-contrast text and controls were retuned to
  meet WCAG AA on light backgrounds, controls gained visible boundaries, surfaces use
  proper container roles, and dialogs consistently use the navy palette.
- **Screen readers and keyboards get first-class treatment**: screens and dialogs expose
  proper semantic roles and live regions (progress and state changes are announced), and
  interactive elements show hover/focus rings so keyboard navigation is visible.
- **Touch targets you can actually hit**: buttons and rows meet the 48dp minimum,
  destructive actions are separated from safe ones (no more accidental "Clear history"
  taps), and the phone layout uses a larger type scale.
- **Download cards tell the whole story**: finalize outcomes are reported precisely
  (what landed where, what failed and why), cards show percentage and ETA while
  downloading, finished history is separated from the active queue, clearing history asks
  for confirmation, and a "Pause all" action is available.
- **Settings polish**: the login action is emphasized, logging out asks for confirmation,
  advanced options moved behind a disclosure, the mirror setting gained a reset, and the
  Wi-Fi-only wording now says "unmetered" networks explicitly.
- **Fewer mis-taps in the download list**: card actions wrap instead of clipping on
  narrow screens, snackbars stop stacking without end, and the storage folder pickers use
  localized titles.
- **The app shell survives rotation**: the selected tab and in-progress screens keep
  their state across rotation and configuration changes on Android.
- **Quitting with active downloads asks first**: closing the desktop window while the
  queue works shows a confirmation and, on confirm, winds the queue and the torrent
  engine down in order instead of killing transfers mid-write.
- **Faster first frame**: the torrent engine now starts asynchronously instead of
  blocking the first render, so launch feels snappier.
- **Desktop window comfort**: a minimum window size keeps the layout intact, size and
  position are remembered between launches, Escape closes dialogs, Cmd+K jumps to search,
  and launching a second instance surfaces the running one instead of doing nothing.
- **Permissions are asked only when needed**: notification and storage permissions are
  requested at the action that requires them, not all at once at first launch.
- **Finished downloads announce themselves**: Windows/Linux get a tray balloon per
  completed download, the cold-start background matches the theme (no white flash in dark
  mode), and the Downloaded tab refreshes live as files land.
- **Search filters and sort chips work with screen readers, keyboards and thumbs**: the format,
  quality and sort chips announce as one choice set with their selected state, show hover, press
  and focus feedback, and meet the minimum touch target (48dp on touch, 24dp on desktop).
- **Cmd/Ctrl+K focuses the search field** — it only switched to the Search tab before. Tab and
  detail changes now fade instead of swapping instantly, and on phones the bottom bar waits
  for the details overlay to finish fading before it comes back.
- **The Downloads header wraps as whole buttons**: at phone width in Russian, "Delete all
  files" used to break inside a word ("Удалит / ь все / файлы"). The separator before a
  destructive action now always stays with its button when a row wraps.
- **Less work on the UI thread**: starting a download no longer parses the torrent there, and
  download cards and the details pane classify titles off it (a card seen before shows its
  chips at once).
- **Download progress on the app icon**: the macOS Dock icon shows overall progress while
  downloads are active (the taskbar elsewhere where the runtime supports it), and on macOS a
  finished download bounces the Dock icon. Windows and Linux keep the tray balloon.

## 0.5.0 (2026-11-21)

- **"Open folder" on Downloaded cards**: every release card gains a button next to Delete
  that opens the file manager right where its files live — Finder reveals and selects the
  album folder on macOS, Explorer highlights it on Windows (`/select,`), Linux opens it
  via `xdg-open` (AWT Desktop fallback); Android deep-links the system Files app into the
  album directory. Failures (folder gone, no file manager) banner instead of failing
  silently.
- **Move downloads when changing folders**: Settings ▸ Storage Change/Reset now shows a
  confirm dialog with a "Move downloaded files to the new folder" checkbox (ticked by
  default). Tick it and the existing albums relocate to the new destination — provider
  moves on Android (`DocumentsContract.moveDocument`, MediaStore entries stay in sync,
  stream-copy fallback), `Files.move` on desktop; a file already present in the target
  is never overwritten (skip-and-keep) and the banner reports moved/skipped counts. Cover
  art keeps its own collection and stays put; untick the box and only future downloads
  change destination — nothing moves.
- **Wi-Fi-only actually enforced on desktop**: the toggle used to be desktop decoration
  ("editable but not enforced"); a new 15s poll of the default-route interface type
  (macOS `route`+`networksetup`, Windows PowerShell `Get-NetRoute`/`Get-NetAdapter`,
  Linux `/proc/net/route`+`/sys`) now pauses the queue on metered-only/offline links and
  resumes when Wi-Fi/LAN returns — the same pause-and-track contract as Android, so
  manual pauses survive and only gate-paused items auto-resume. A failed probe never
  blocks downloads.
- **Desktop rail gets a brand mark**: the floating accent bar above the navigation rail (an
  anchor-less stray line) is replaced with the waveform glyph from the launcher icon, drawn
  in the theme's primary color with a soft glow — the rail now opens with the brand instead
  of a bare accent.
- **Windows: album names Windows cannot store**: a release titled exactly a reserved device
  name (CON, AUX, NUL, COM1…) could never be moved into the library on Windows — the finalize
  failed permanently for the whole batch. Reserved names now get a trailing underscore; on
  macOS/Android nothing changes.
- **Windows: sign-in browser closes gracefully**: the capture browser was force-terminated
  on Windows (`TerminateProcess`), skipping Chromium's clean-shutdown cookie flush — the
  kept login profile could miss the just-issued session/challenge cookies, making Cloudflare
  retries cold. The browser now gets a WM_CLOSE close first (macOS unchanged: SIGTERM was
  already graceful).
- **Search filters**: results can be narrowed by format (Audio / Video / Books) and, within
  Audio, by quality (Any / Lossless / Lossy) — the same title classification the row chips display,
  applied client-side over already-loaded pages (no re-fetches). Unclassifiable audio stays
  visible under a quality filter, so rows never silently vanish.
- **Torrent file chooser**: every folder starts expanded (nested album collections show all
  tracks up front), folder rows show a file count next to the size, backslash paths from the
  engine now nest correctly, and initial downloads check every file instead of none. The
  dialog scrolls properly again (fixed-height viewport; composing a fully-expanded
  discography at once had crashed the macOS UI thread).
- **Build**: all modules pin the Temurin JDK 21 toolchain (the jpackaged runtime is jlinked
  from it), auto-provisioned via the foojay resolver when absent.

## 0.4.3 (2026-11-09)

- **Fixed the desktop sign-in losing the browser**: Chrome writes its DevTools port to
  `DevToolsActivePort` and never deletes that file, so the next sign-in read the port
  of the *previous* run, talked to a dead port for 25 seconds and then closed the
  browser window while the user was still logging in ("browser did not open a debug
  port"). The sign-in now clears the stale file before launching and verifies the
  port before trusting it, so the app stays connected to the browser and picks the
  session up as soon as the login cookie appears.

## 0.4.2 (2026-11-09)

- **Fixed the Cloudflare login loop for real**: opening the sign-in browser with a
  DevTools port makes Chrome report `navigator.webdriver = true`, which Cloudflare's
  bot management treats as automation — it challenges the login page and keeps
  re-challenging it after the "Verify you are human" check is ticked. The sign-in
  browser now launches with `--disable-blink-features=AutomationControlled`, so the
  page looks like an ordinary browser again: measured against the live site, the
  login form now loads directly with no challenge at all.

## 0.4.1 (2026-11-06)

- **Fixed the desktop login CAPTCHA loop**: browser sign-in no longer trips
  Cloudflare's automation detection — the capture attaches a single quiet DevTools
  session (no `Network.enable` churn) instead of reconnecting every 1.5 s, and the
  sign-in browser now uses a persistent profile (`~/.surgemusic/login-profile`), so
  the challenge state survives between attempts and retries start warm. If the check
  still repeats for a minute, the app now shows a hint (retry / manual cookie paste)
  instead of waiting silently.

## 0.4.0 (2026-11-06)

- **Reliability pass on the download engine**: tracker announces now send the correct
  raw `info_hash` (they were double-encoded, so the VPN tracker shim never delivered
  peers); pause/cancel/file-selection during a download's first moments can no longer
  wedge an item at 100% or leave a cancelled torrent running; disk errors now surface
  as FAILED instead of an eternal 0% spinner.
- **Downloads survive restarts**: the queue — and now the finished/failed history
  (newest 100) — is persisted to disk and restored on launch; orphaned staging folders
  are swept automatically.
- **Android 15 background-download quota**: the foreground service tracks its dataSync
  budget and pauses gracefully before the 6-hour system limit, resuming when the
  window reopens — no more force-stops mid-discography.
- **Desktop session security**: the rutracker cookie moves into the OS credential
  vault (macOS Keychain / Windows DPAPI / Linux secret-tool) with automatic migration
  from the old plaintext file; remaining file stores write atomically with 0600 perms.
- **Desktop polish**: storage-folder picker works on Windows/Linux (not just macOS),
  re-downloading no longer silently overwrites existing files (auto-renames instead),
  the app takes a single-instance lock and logs crashes to `~/.surgemusic/crash.log`,
  and UI language follows OS-language changes live.
- **Search fixes**: pagination no longer fetches the wrong query after editing the
  field, duplicate rows across pages can't crash the results list, and a new search
  cancels the stale one.
- **Settings that apply live**: the concurrent-downloads slider now affects the
  running queue; settings keys/defaults are shared across platforms.
- **Windows 11 (x64) desktop**: the same Compose Multiplatform app — identical UI,
  themes, login flow and libtorrent engine — packaged as a per-user MSI + EXE
  installer (Start-menu shortcuts, app icon, fixed upgrade UUID for clean updates).
- Native engine wired per platform from one build: each installer ships only its own
  OS's jlibtorrent native (macOS ARM64 / Windows x64 / Linux x64), selected by the
  host OS at build time.
- One-click browser sign-in on Windows: finds Chrome, Edge (preinstalled on
  Windows 11), Yandex, Brave, Chromium or Opera in `Program Files`,
  `Program Files (x86)` and `%LOCALAPPDATA%`.
- Windows window chrome follows the app theme: the caption is painted in the app's
  own colours via DWM (Windows 11) with a dark-mode flag fallback (Windows 10) —
  the Windows twin of the macOS title-bar overlay.
- Default video library on Windows/Linux is `~/Videos/SurgeMedia` (`~/Movies/`
  stays on macOS); settings labels match.
- CI gains a Windows job: the JVM test suites run with the Windows native engine,
  then the MSI/EXE installers are packaged and uploaded as build artifacts.

## 0.3.0 (2026-10-27)

- New app icon: a cyberpunk "Surge Wave" mark — a neon waveform with a trailing
  magenta echo — rebuilt as vector art on the app's own palette. The macOS `.app`
  now ships a real `.icns` (it previously fell back to the default Compose icon),
  and the Android launcher icon gains a proper Android 13 themed/monochrome layer.
- Cleaner UI: compact macOS-friendly type scale (no more all-caps/wide tracking),
  rounded corners, softer glow — same Surge identity, calmer presentation.
- Storage settings: pick your own music and video folders (native chooser on macOS,
  system folder picker on Android). Folders under Android's standard media roots stay
  MediaStore-indexed; any other folder is written via SAF. "Delete all" never sweeps a
  custom folder — deletes there stay per-release/per-download.
- Selective torrent download: multi-file torrents open a file chooser before
  downloading; only the checked files are fetched (engine-level skip priorities).
  Files are grouped into a folder tree with cascading checkboxes — one tap on an album
  folder selects the whole album.
- Grow downloads in place: "Add files" on a Downloads card opens the same chooser with
  already-downloaded files locked. Running/paused downloads pick the new folders up via
  live file-priority updates; completed downloads restart wanting only the new files and
  finalize them into the same library folder.

## 0.2.0 (2026-10-19)

- Surge UI redesign: dual-scheme theme, adaptive shell (bottom bar / rail / list-detail).
- Downloaded tab: media libraries grouped from MediaStore, per-item and bulk delete.
- Russian localization + in-app language option (System / English / Русский), applies
  instantly and persists; localized download notifications on Russian-locale devices.
- Release readiness: env-driven release signing (`SURGEMUSIC_*`), CI builds and tests
  the Android app, MIT license, bilingual privacy policy (`docs/PRIVACY.md`),
  publishing plan (`docs/PUBLISHING.md`), version sync (`Version.APP` = `versionName`).
- Earlier (0.1.x): shared core + CLI, Android app with rutracker search, in-app WebView
  login, libtorrent downloads into public media libraries, Wi-Fi-only gate, sorting,
  download history, media-info details.
