package com.surgemusic.app.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.surgemusic.app.AppLanguage
import com.surgemusic.app.ThemeMode
import com.surgemusic.app.session.Session
import com.surgemusic.app.session.formatTimestamp
import com.surgemusic.app.ui.components.SurgeButton
import com.surgemusic.app.ui.components.SurgeConfirmDialog
import com.surgemusic.app.ui.components.SurgePanel
import com.surgemusic.app.ui.components.SurgeResultBanner
import com.surgemusic.app.ui.components.SurgeSectionHeader
import com.surgemusic.app.ui.components.SurgeSegmentedControl
import com.surgemusic.app.ui.components.SurgeTextField
import com.surgemusic.app.ui.components.SurgeTextButton
import com.surgemusic.app.ui.components.surgeFocusRing
import com.surgemusic.app.ui.components.surgeStateWash
import com.surgemusic.app.ui.strings.AppStrings
import com.surgemusic.app.ui.strings.LocalStrings
import com.surgemusic.app.ui.theme.surgeControlBorder
import com.surgemusic.core.Version
import kotlin.math.roundToInt

/**
 * Width at or above which the settings panels flow into two columns (tablet/desktop);
 * below it they stack in one centered column like on phones.
 */
private val TwoColumnBreakpoint = 720.dp

/** Centered content cap for wide windows. */
private val MaxContentWidth = 1040.dp

/**
 * Settings tab (plan Task 9): Session (status, Log in / Validate / Log out), Appearance
 * (theme: System / Light / Dark; language: System / English / Русский), Manual import
 * (advanced, collapsed by default — audit C9), Network (unmetered-only switch, mirror
 * URL, 1–5 concurrent downloads slider), About.
 *
 * "Log in" calls [onLogin] — `App` renders the platform `WebViewLoginScreen` over the tab.
 * Validation results are shown inline (commonMain has no toasts). Log out confirms first
 * (audit C9) before the session is cleared.
 *
 * Tablet/desktop (≥ [TwoColumnBreakpoint]): Session + Network in the left column, Manual
 * import + About in the right, so the whole tab fits without scrolling; the block is
 * capped at [MaxContentWidth] and centered. The panels carry the surge border as their
 * one separator style — no divider rules between them (audit C9).
 */
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    modifier: Modifier = Modifier,
    onLogin: () -> Unit = {},
) {
    val session by viewModel.session.collectAsState()
    val wifiOnly by viewModel.wifiOnly.collectAsState()
    val mirror by viewModel.mirror.collectAsState()
    val concurrentDownloads by viewModel.concurrentDownloads.collectAsState()
    val themeMode by viewModel.themeMode.collectAsState()
    val language by viewModel.language.collectAsState()
    val musicFolder by viewModel.musicFolder.collectAsState()
    val videoFolder by viewModel.videoFolder.collectAsState()
    val validating by viewModel.validating.collectAsState()
    val validationStatus by viewModel.validationStatus.collectAsState()
    val pendingFolderChange by viewModel.pendingFolderChange.collectAsState()
    val storageMessage by viewModel.storageMessage.collectAsState()
    val strings = LocalStrings.current
    var showLogOutConfirm by remember { mutableStateOf(false) }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val twoColumns = maxWidth >= TwoColumnBreakpoint
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = MaxContentWidth)
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                storageMessage?.let { msg ->
                    SurgeResultBanner(
                        text = when (msg) {
                            is StorageMessage.MovedFiles -> strings.movedFiles(msg.moved, msg.skipped)
                            is StorageMessage.MoveFailed -> strings.moveFailed(msg.detail)
                        },
                        onDismiss = viewModel::consumeStorageMessage,
                    )
                }
                if (twoColumns) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            SessionPanel(
                                session = session,
                                validating = validating,
                                validationStatus = validationStatus,
                                onLogin = onLogin,
                                onValidate = viewModel::validate,
                                onLogOut = { showLogOutConfirm = true },
                            )
                            Spacer(Modifier.height(16.dp))
                            NetworkPanel(
                                wifiOnly = wifiOnly,
                                onWifiOnlyChange = viewModel::setWifiOnly,
                                mirror = mirror,
                                onApplyMirror = viewModel::applyMirror,
                                concurrentDownloads = concurrentDownloads,
                                onConcurrentChange = viewModel::setConcurrentDownloads,
                            )
                            Spacer(Modifier.height(16.dp))
                            StoragePanel(
                                musicFolder = musicFolder,
                                videoFolder = videoFolder,
                                musicDefault = viewModel.musicFolderDefaultLabel,
                                videoDefault = viewModel.videoFolderDefaultLabel,
                                onPickMusic = viewModel::pickMusicFolder,
                                onPickVideo = viewModel::pickVideoFolder,
                                onResetMusic = viewModel::resetMusicFolder,
                                onResetVideo = viewModel::resetVideoFolder,
                            )
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            AppearancePanel(
                                themeMode = themeMode,
                                onThemeModeChange = viewModel::setThemeMode,
                                language = language,
                                onLanguageChange = viewModel::setLanguage,
                            )
                            Spacer(Modifier.height(16.dp))
                            ManualImportPanel(onImport = viewModel::importSession)
                            Spacer(Modifier.height(16.dp))
                            AboutPanel()
                        }
                    }
                } else {
                    SessionPanel(
                        session = session,
                        validating = validating,
                        validationStatus = validationStatus,
                        onLogin = onLogin,
                        onValidate = viewModel::validate,
                        onLogOut = { showLogOutConfirm = true },
                    )
                    Spacer(Modifier.height(16.dp))
                    AppearancePanel(
                        themeMode = themeMode,
                        onThemeModeChange = viewModel::setThemeMode,
                        language = language,
                        onLanguageChange = viewModel::setLanguage,
                    )
                    Spacer(Modifier.height(16.dp))
                    ManualImportPanel(onImport = viewModel::importSession)
                    Spacer(Modifier.height(16.dp))
                    NetworkPanel(
                        wifiOnly = wifiOnly,
                        onWifiOnlyChange = viewModel::setWifiOnly,
                        mirror = mirror,
                        onApplyMirror = viewModel::applyMirror,
                        concurrentDownloads = concurrentDownloads,
                        onConcurrentChange = viewModel::setConcurrentDownloads,
                    )
                    Spacer(Modifier.height(16.dp))
                    StoragePanel(
                        musicFolder = musicFolder,
                        videoFolder = videoFolder,
                        musicDefault = viewModel.musicFolderDefaultLabel,
                        videoDefault = viewModel.videoFolderDefaultLabel,
                        onPickMusic = viewModel::pickMusicFolder,
                        onPickVideo = viewModel::pickVideoFolder,
                        onResetMusic = viewModel::resetMusicFolder,
                        onResetVideo = viewModel::resetVideoFolder,
                    )
                    Spacer(Modifier.height(16.dp))
                    AboutPanel()
                }
            }
        }

        // Folder-change confirm (Settings ▸ Storage): pick/reset park a FolderChange; this
        // dialog shows the destination and the move checkbox before anything is applied.
        pendingFolderChange?.let { change ->
            FolderChangeDialog(
                kindLabel = if (change.isVideo) strings.videoFolderLabel else strings.musicFolderLabel,
                newPath = when {
                    change.to.isNotBlank() -> change.to
                    change.isVideo -> viewModel.videoFolderDefaultLabel
                    else -> viewModel.musicFolderDefaultLabel
                },
                onConfirm = { moveFiles -> viewModel.confirmFolderChange(change, moveFiles) },
                onDismiss = viewModel::cancelFolderChange,
            )
        }

        // Log out now confirms like the destructive deletes do (audit C9): it clears the
        // saved rutracker session on this device, and searching needs a new login after.
        if (showLogOutConfirm) {
            SurgeConfirmDialog(
                text = strings.confirmLogOut,
                title = strings.logOut,
                confirmLabel = strings.logOut,
                onConfirm = {
                    showLogOutConfirm = false
                    viewModel.logOut()
                },
                onDismiss = { showLogOutConfirm = false },
            )
        }
    }
}

/**
 * Confirmation for a Settings ▸ Storage folder change/reset: shows the destination and the
 * "move downloaded files" checkbox (default on — the common case is relocating an existing
 * library). Confirm applies the setting and, ticked, the platform move (skip-and-keep on
 * name collisions); Cancel drops the parked [FolderChange] without touching anything.
 */
@Composable
private fun FolderChangeDialog(
    kindLabel: String,
    newPath: String,
    onConfirm: (moveFiles: Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val strings = LocalStrings.current
    var moveChecked by remember { mutableStateOf(true) }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val hovered by interactionSource.collectIsHoveredAsState()
    val focused by interactionSource.collectIsFocusedAsState()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = kindLabel,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
        },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = strings.folderChangeBody(newPath),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(
                    modifier = Modifier
                        .padding(top = 8.dp)
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .surgeStateWash(
                            hovered = hovered,
                            pressed = pressed,
                            color = MaterialTheme.colorScheme.primary,
                            shape = MaterialTheme.shapes.small,
                        )
                        .surgeFocusRing(
                            focused = focused,
                            color = MaterialTheme.colorScheme.surgeControlBorder,
                            shape = MaterialTheme.shapes.small,
                        )
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            role = Role.Checkbox,
                        ) { moveChecked = !moveChecked }
                        .semantics { selected = moveChecked },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = moveChecked,
                        onCheckedChange = { moveChecked = it },
                        colors = CheckboxDefaults.colors(
                            checkedColor = MaterialTheme.colorScheme.primary,
                            checkmarkColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                    )
                    Text(
                        text = strings.moveDownloadsCheckbox,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
            }
        },
        confirmButton = {
            SurgeTextButton(text = strings.changeFolder, onClick = { onConfirm(moveChecked) })
        },
        dismissButton = {
            SurgeTextButton(text = strings.cancel, onClick = onDismiss)
        },
    )
}

@Composable
private fun SessionPanel(
    session: Session?,
    validating: Boolean,
    validationStatus: ValidationOutcome,
    onLogin: () -> Unit,
    onValidate: () -> Unit,
    onLogOut: () -> Unit,
) {
    val strings = LocalStrings.current
    SurgePanel(modifier = Modifier.fillMaxWidth()) {
        SurgeSectionHeader(strings.sessionHeader, modifier = Modifier.padding(bottom = 4.dp))
        Text(
            text = when (val s = session) {
                null -> strings.notLoggedIn
                else -> strings.loggedInAt(formatTimestamp(s.savedAtEpochMs))
            },
            style = MaterialTheme.typography.bodyMedium,
        )
        // Logged out, logging in is the primary action (audit C9: the filled button used
        // to be "Validate") — filled "Log in" first, "Validate" demoted to a text button;
        // with a session saved the emphasis swaps back to Validate.
        Row(modifier = Modifier.padding(top = 8.dp)) {
            if (session == null) {
                SurgeButton(text = strings.logIn, onClick = onLogin)
                SurgeTextButton(
                    text = strings.validate,
                    onClick = onValidate,
                    enabled = !validating,
                    modifier = Modifier.padding(start = 8.dp),
                )
            } else {
                SurgeTextButton(text = strings.logIn, onClick = onLogin)
                SurgeButton(
                    text = strings.validate,
                    onClick = onValidate,
                    enabled = !validating,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
            SurgeTextButton(
                text = strings.logOut,
                onClick = onLogOut,
                tint = MaterialTheme.colorScheme.error,
                enabled = session != null,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
        if (validating) {
            CircularProgressIndicator(Modifier.padding(top = 8.dp))
        } else {
            val (text, ok) = when (validationStatus) {
                ValidationOutcome.Idle -> null to true
                ValidationOutcome.Ok -> strings.validationOk to true
                ValidationOutcome.CookieHeaderEmpty -> strings.importFailedEmptyCookie to false
                is ValidationOutcome.Failed ->
                    strings.sessionCheckFailed(validationStatus.detail ?: strings.unknownError) to false
            }
            if (text != null) {
                Text(
                    text = text,
                    modifier = Modifier.padding(top = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (ok) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                )
            }
        }
    }
}

/** Theme display label; the color-matching enum names stay English (data keys). */
private fun themeLabel(mode: ThemeMode, strings: AppStrings): String = when (mode) {
    ThemeMode.SYSTEM -> strings.themeSystem
    ThemeMode.LIGHT -> strings.themeLight
    ThemeMode.DARK -> strings.themeDark
}

/** Language display label; resolved inside composition so a switch re-resolves instantly. */
private fun languageLabel(language: AppLanguage, strings: AppStrings): String = when (language) {
    AppLanguage.SYSTEM -> strings.languageSystem
    AppLanguage.ENGLISH -> strings.languageEnglish
    AppLanguage.RUSSIAN -> strings.languageRussian
}

@Composable
private fun AppearancePanel(
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
    language: AppLanguage,
    onLanguageChange: (AppLanguage) -> Unit,
) {
    val strings = LocalStrings.current
    SurgePanel(modifier = Modifier.fillMaxWidth()) {
        SurgeSectionHeader(strings.appearanceHeader, modifier = Modifier.padding(bottom = 4.dp))
        Text(
            strings.themeCaption,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SurgeSegmentedControl(
            options = ThemeMode.entries.toList(),
            selected = themeMode,
            onSelect = onThemeModeChange,
            label = { themeLabel(it, strings) },
            modifier = Modifier.padding(top = 8.dp),
        )
        Text(
            strings.languageCaption,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 12.dp),
        )
        SurgeSegmentedControl(
            options = AppLanguage.entries.toList(),
            selected = language,
            onSelect = onLanguageChange,
            label = { languageLabel(it, strings) },
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

/**
 * Manual cookie import (advanced fallback): collapsed by default (audit C9) behind a
 * disclosure header row — the full instructions and fields appear only when expanded,
 * with the expand affordance and an Expanded/Collapsed state description for readers.
 */
@Composable
private fun ManualImportPanel(onImport: (cookieHeader: String, userAgent: String) -> Unit) {
    val strings = LocalStrings.current
    var expanded by remember { mutableStateOf(false) }
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val hovered by interactionSource.collectIsHoveredAsState()
    val focused by interactionSource.collectIsFocusedAsState()
    SurgePanel(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(MaterialTheme.shapes.small)
                .surgeStateWash(
                    hovered = hovered,
                    pressed = pressed,
                    color = MaterialTheme.colorScheme.primary,
                    shape = MaterialTheme.shapes.small,
                )
                .surgeFocusRing(
                    focused = focused,
                    color = MaterialTheme.colorScheme.surgeControlBorder,
                    shape = MaterialTheme.shapes.small,
                )
                .clickable(
                    interactionSource = interactionSource,
                    indication = null,
                    role = Role.Button,
                ) { expanded = !expanded }
                .semantics {
                    stateDescription = if (expanded) strings.disclosureExpanded else strings.disclosureCollapsed
                }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SurgeSectionHeader(strings.manualImportHeader)
            Spacer(Modifier.weight(1f))
            Icon(
                imageVector = Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.rotate(if (expanded) 0f else -90f),
            )
        }
        Text(
            text = if (expanded) strings.manualImportBody else strings.manualImportCollapsedHint,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
        if (expanded) {
            ManualImportFields(onImport = onImport)
        }
    }
}

@Composable
private fun NetworkPanel(
    wifiOnly: Boolean,
    onWifiOnlyChange: (Boolean) -> Unit,
    mirror: String,
    onApplyMirror: (String) -> Unit,
    concurrentDownloads: Int,
    onConcurrentChange: (Int) -> Unit,
) {
    val strings = LocalStrings.current
    SurgePanel(modifier = Modifier.fillMaxWidth()) {
        SurgeSectionHeader(strings.networkHeader, modifier = Modifier.padding(bottom = 4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = strings.wifiOnlyLabel,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
            )
            Switch(
                checked = wifiOnly,
                onCheckedChange = onWifiOnlyChange,
                colors = SwitchDefaults.colors(
                    checkedTrackColor = MaterialTheme.colorScheme.primary,
                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                    uncheckedTrackColor = MaterialTheme.colorScheme.surfaceVariant,
                    // Off state is boundary-only — strong control token, not the faint outline.
                    uncheckedBorderColor = MaterialTheme.colorScheme.surgeControlBorder,
                    uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            )
        }
        MirrorField(committed = mirror, onApply = onApplyMirror)
        // The value lives in a local during a drag gesture and commits once in
        // onValueChangeFinished — persisting per drag tick wrote the settings store on
        // every intermediate position.
        var dragValue by remember { mutableStateOf<Int?>(null) }
        val effective = dragValue ?: concurrentDownloads
        Text(
            text = strings.concurrentDownloads(effective),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 8.dp),
        )
        Slider(
            value = effective.toFloat(),
            onValueChange = { dragValue = it.roundToInt() },
            onValueChangeFinished = {
                dragValue?.let(onConcurrentChange)
                dragValue = null
            },
            valueRange = 1f..5f,
            steps = 3, // discrete stops at 1, 2, 3, 4, 5
            colors = SliderDefaults.colors(
                activeTrackColor = MaterialTheme.colorScheme.primary,
                // The unfilled track is part of the slider's visible boundary — strong
                // control token, not the faint outline.
                inactiveTrackColor = MaterialTheme.colorScheme.surgeControlBorder,
                thumbColor = MaterialTheme.colorScheme.primary,
            ),
        )
    }
}

/**
 * Storage (Settings ▸ Storage): one row per media kind — label, the active destination
 * (custom path, or the platform default label), Change (platform folder picker) and, when
 * a custom folder is active, Reset back to the default. The path values are opaque here
 * (absolute path on desktop, SAF tree URI on android) — only their emptiness is meaningful
 * to commonMain.
 */
@Composable
private fun StoragePanel(
    musicFolder: String,
    videoFolder: String,
    musicDefault: String,
    videoDefault: String,
    onPickMusic: () -> Unit,
    onPickVideo: () -> Unit,
    onResetMusic: () -> Unit,
    onResetVideo: () -> Unit,
) {
    val strings = LocalStrings.current
    SurgePanel(modifier = Modifier.fillMaxWidth()) {
        SurgeSectionHeader(strings.storageHeader, modifier = Modifier.padding(bottom = 4.dp))
        Text(
            strings.storageCaption,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        FolderRow(
            label = strings.musicFolderLabel,
            path = musicFolder.ifBlank { musicDefault },
            custom = musicFolder.isNotBlank(),
            onChange = onPickMusic,
            onReset = onResetMusic,
            modifier = Modifier.padding(top = 8.dp),
        )
        FolderRow(
            label = strings.videoFolderLabel,
            path = videoFolder.ifBlank { videoDefault },
            custom = videoFolder.isNotBlank(),
            onChange = onPickVideo,
            onReset = onResetVideo,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
private fun FolderRow(
    label: String,
    path: String,
    custom: Boolean,
    onChange: () -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val strings = LocalStrings.current
    Column(modifier = modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            if (custom) {
                SurgeTextButton(
                    text = strings.resetFolder,
                    onClick = onReset,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(end = 12.dp),
                )
            }
            SurgeTextButton(text = strings.changeFolder, onClick = onChange)
        }
        Text(
            text = path,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun AboutPanel() {
    val strings = LocalStrings.current
    SurgePanel(modifier = Modifier.fillMaxWidth()) {
        SurgeSectionHeader(strings.aboutHeader, modifier = Modifier.padding(bottom = 4.dp))
        Text(
            text = strings.aboutVersion(Version.APP),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = strings.aboutBody,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun ManualImportFields(onImport: (cookieHeader: String, userAgent: String) -> Unit) {
    val strings = LocalStrings.current
    var cookieHeader by remember { mutableStateOf("") }
    var userAgent by remember { mutableStateOf("") }
    SurgeTextField(
        value = cookieHeader,
        onValueChange = { cookieHeader = it },
        label = strings.cookieHeaderLabel,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        minLines = 2,
        maxLines = 4,
    )
    SurgeTextField(
        value = userAgent,
        onValueChange = { userAgent = it },
        label = strings.userAgentLabel,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        singleLine = true,
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        horizontalArrangement = Arrangement.End,
    ) {
        SurgeButton(
            text = strings.importButton,
            onClick = {
                onImport(cookieHeader, userAgent)
                cookieHeader = ""
                userAgent = ""
            },
            enabled = cookieHeader.isNotBlank(),
        )
    }
}

/**
 * Mirror URL with local edit state; "Apply" commits (per-keystroke writes would churn
 * SharedPreferences and rebuild the tracker client on half-typed URLs). Any change
 * applies — including clearing the field, which restores the rutracker default (audit
 * C9; Apply used to require non-blank input, so the mirror could never be reset).
 */
@Composable
private fun MirrorField(committed: String, onApply: (String) -> Unit) {
    val strings = LocalStrings.current
    var text by remember(committed) { mutableStateOf(committed) }
    SurgeTextField(
        value = text,
        onValueChange = { text = it },
        label = strings.mirrorUrlLabel,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        singleLine = true,
    )
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalArrangement = Arrangement.End,
    ) {
        SurgeButton(
            text = strings.applyButton,
            onClick = { onApply(text) },
            enabled = text.trim() != committed.trim(),
        )
    }
    Text(
        text = strings.mirrorDefaultHint,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp),
    )
}
