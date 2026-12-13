package com.phonetts.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.phonetts.app.BuildConfig
import com.phonetts.app.backup.BackupSection
import com.phonetts.app.support.AboutSupport
import com.phonetts.app.ui.nav.SettingsRow
import com.phonetts.app.ui.theme.PhoneTtsLayout
import com.phonetts.app.ui.theme.SectionHeading
import com.phonetts.app.ui.theme.SupportingText
import com.phonetts.core.audio.transform.BassCut
import com.phonetts.core.audio.transform.DeEsser
import com.phonetts.core.audio.transform.PresenceBoost
import com.phonetts.core.audio.transform.TempoStretch
import com.phonetts.core.prefs.AppTheme
import com.phonetts.core.prefs.ReadingTextPreferences
import com.phonetts.core.update.ApkDownloadState
import com.phonetts.core.update.UpdateStatus

/** Version/update-check state Settings needs, bundled so [SettingsScreen] stays under detekt's
 * function-parameter-count limit (mirrors [ManageFilterState]-style bundling elsewhere). */
data class SettingsUpdateInfo(
    val currentVersion: String,
    val update: UpdateStatus?,
    val updateDownload: ApkDownloadState,
    val checkStatus: String?,
    val repoUrl: String,
)

/** The update-check actions, bundled for the same reason as [SettingsUpdateInfo]. */
data class SettingsUpdateActions(
    val onCheckForUpdates: () -> Unit,
    val onDownloadUpdate: () -> Unit,
    val onCancelUpdateDownload: () -> Unit,
)

/**
 * Settings: a grouped list-of-rows screen, like Android's own Settings app - the "set once and
 * forget" knobs, PLUS the theme picker and "About & updates" (moved here from Help - a stateful
 * preference control doesn't belong on a help page), PLUS rows that navigate to Stats, Benchmarks,
 * and Help (one bottom-nav destination reached from one screen instead of three separate top-level
 * drawer rows). [onNavigateRow] is one callback for all three - adding a fourth row needs no new
 * parameter here, only a new [SettingsRow] entry.
 */
@Composable
fun SettingsScreen(
    viewModel: TtsViewModel,
    updateInfo: SettingsUpdateInfo,
    updateActions: SettingsUpdateActions,
    currentTheme: AppTheme,
    onThemeSelected: (AppTheme) -> Unit,
    onNavigateRow: (SettingsRow) -> Unit,
) {
    val state by viewModel.state.collectAsState()
    val uriHandler = LocalUriHandler.current
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = PhoneTtsLayout.margin, vertical = PhoneTtsLayout.gap),
        verticalArrangement = Arrangement.spacedBy(PhoneTtsLayout.sectionGap),
    ) {
        SettingsSection("Reading and appearance") {
            FontSizeSetting(state, viewModel)
            ThemeSetting(currentTheme, onThemeSelected)
        }

        AudioSettings(state, viewModel)

        SettingsSection("Playback and memory") {
            SettingToggle(
                "Use less audio memory",
                "Keep 30 seconds of audio in memory instead of 2 minutes. Older audio is saved to disk in either mode.",
                state.longDocumentMode,
                viewModel::setLongDocumentMode,
            )
        }

        SettingsSection("Automation") {
            var automationEnabled by remember { mutableStateOf(viewModel.externalAutomationEnabled()) }
            SettingToggle(
                "Allow external synthesis",
                "Apps such as Tasker can generate audio when their request grants access to an output file.",
                automationEnabled,
                { enabled ->
                    viewModel.setExternalAutomationEnabled(enabled)
                    automationEnabled = enabled
                },
            )
            TextButton(onClick = { uriHandler.openUri("${updateInfo.repoUrl}/blob/main/docs/play/device-qa.md") }) {
                Text("Automation setup guide")
            }
        }

        SettingsSection("App data backup and restore") { BackupSection(showHeading = false) }

        SettingsSection("Tools") {
            SettingsRow.entries.filterNot { it == SettingsRow.HELP }.forEachIndexed { index, row ->
                if (index > 0) HorizontalDivider()
                NavigationRow(row, onClick = { onNavigateRow(row) })
            }
        }
        SettingsSection("Help and support") {
            NavigationRow(SettingsRow.HELP, onClick = { onNavigateRow(SettingsRow.HELP) })
            AboutSupport(updateInfo.currentVersion, updateInfo.repoUrl, state.selected)
        }
        if (BuildConfig.GITHUB_DISTRIBUTION) UpdatesSection(updateInfo, updateActions)
    }
}

@Composable
internal fun AudioProcessingSettings(state: TtsViewModel.UiState, viewModel: TtsViewModel) {
    SettingsSection("Audio cleanup · export") {
        SettingToggle(
            "Trim silence",
            "Remove leading and trailing silence from each clip.",
            state.trimSilence,
            viewModel::setTrimSilence,
        )
        SettingToggle(
            "Normalize volume",
            "Even out loudness so clips play at a consistent level.",
            state.normalizeVolume,
            viewModel::setNormalizeVolume,
        )
        SettingToggle(
            "Crossfade joins",
            "Blend sentence joins so they don't click or jump.",
            state.crossfadeJoins,
            viewModel::setCrossfadeJoins,
        )
    }

    SettingsSection("Equalization · export") {
        SettingToggle(
            BassCut().displayName,
            "Cut low rumble for a clearer voice.",
            state.bassCut,
            viewModel::setBassCut,
        )
        SettingToggle(
            PresenceBoost().displayName,
            "Lift the presence range so speech sits forward.",
            state.presenceBoost,
            viewModel::setPresenceBoost,
        )
        SettingToggle(DeEsser().displayName, "Tame harsh \"s\" sounds.", state.deEss, viewModel::setDeEss)
    }

    SettingsSection("Playback tempo") {
        SettingToggle(
            "Pitch-preserving playback speed",
            "Change listening speed while preserving pitch. Applies to playback.",
            state.tempoBoost,
            viewModel::setTempoBoost,
        )
        if (state.tempoBoost) {
            Text(
                "Tempo ${"%.1f".format(state.tempoFactor)}x · ${TempoStretch.MIN_FACTOR}x–${TempoStretch.MAX_FACTOR}x",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Slider(
                value = state.tempoFactor,
                onValueChange = viewModel::setTempoFactor,
                valueRange = TempoStretch.MIN_FACTOR..TempoStretch.MAX_FACTOR,
            )
        }
    }
    TextButton(onClick = viewModel::resetAudioProcessing) { Text("Reset processing") }
}

@Composable
private fun SettingsSection(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(PhoneTtsLayout.tight)) {
        SectionHeading(title, Modifier.padding(bottom = PhoneTtsLayout.tight))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        content()
    }
}

/** A labeled toggle with a one-line description underneath, so each knob explains itself (issue #123).
 * The whole row - not just the [Switch] - is the tap target and the one accessibility node (issue
 * #141): [Modifier.toggleable] moves the click/[Role.Switch] semantics to the row itself (so its
 * touch target is the full row height, well past the 48dp minimum, not just the Switch's own bounds),
 * and [Modifier.semantics] with `mergeDescendants = true` merges the title + subtitle Text into that
 * one node so TalkBack announces "title, subtitle, switch, on/off" once instead of three separate
 * stops. The [Switch] itself gets `onCheckedChange = null` so it stops being its own second,
 * redundant click target. */
@Composable
private fun SettingToggle(
    title: String,
    subtitle: String,
    checked: Boolean,
    onChecked: (Boolean) -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .toggleable(value = checked, onValueChange = onChecked, role = Role.Switch)
                .semantics(mergeDescendants = true) {}
                .padding(vertical = PhoneTtsLayout.tight),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // weight(1f) lets the title/subtitle wrap within their own share of the row rather than
        // pushing the fixed-size Switch off-screen (issues #20/#21).
        Column(modifier = Modifier.weight(1f)) {
            Text(title)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null)
    }
}

/**
 * Reading font size (issue #29): scales the Home reading/editing text on TOP of the system font
 * size. Bounds come from [ReadingTextPreferences] (SSOT for them).
 */
@Composable
private fun FontSizeSetting(
    state: TtsViewModel.UiState,
    viewModel: TtsViewModel,
) {
    Text("Reading text size", style = MaterialTheme.typography.bodyMedium)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // The visible "A-"/"A+" glyphs read literally to TalkBack ("A dash", "A plus") with no other
        // clue what they do - an explicit contentDescription overrides that with the actual action
        // (issue #141) while leaving the compact glyph for sighted users.
        OutlinedButton(
            onClick = viewModel::decreaseTextScale,
            enabled = state.readingScale > ReadingTextPreferences.MIN_SCALE,
            modifier = Modifier.semantics { contentDescription = "Decrease text size" },
        ) { Text("A-") }
        OutlinedButton(
            onClick = viewModel::increaseTextScale,
            enabled = state.readingScale < ReadingTextPreferences.MAX_SCALE,
            modifier = Modifier.semantics { contentDescription = "Increase text size" },
        ) { Text("A+") }
        Text("${"%.0f".format(state.readingScale * PERCENT)}%", style = MaterialTheme.typography.bodyMedium)
    }
    val readingStyle = MaterialTheme.typography.bodyLarge
    Text("Sample reading text", style = readingStyle.copy(fontSize = readingStyle.fontSize * state.readingScale))
    HorizontalDivider()
}

// The reading-friendly theme picker (issue #12: a dropdown, not one radio row per theme). Options
// are derived from AppTheme.entries and labeled by AppTheme.displayName (SSOT: the enum is the
// single authority for which themes exist and what they're called). Moved here from Help - a
// stateful preference control does not belong on a help page.
@Composable
private fun ThemeSetting(currentTheme: AppTheme, onThemeSelected: (AppTheme) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.fillMaxWidth().clickable(onClickLabel = "Choose theme") { expanded = true }
                .heightIn(min = PhoneTtsLayout.touchTarget),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(PhoneTtsLayout.gap),
        ) {
            Column(Modifier.weight(1f)) {
                Text("Theme")
                SupportingText(currentTheme.displayName)
            }
            Icon(Icons.Filled.ChevronRight, contentDescription = null)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            AppTheme.entries.forEach { theme ->
                DropdownMenuItem(
                    text = { Text(theme.displayName) },
                    onClick = { onThemeSelected(theme); expanded = false },
                )
            }
        }
    }
}

// Version + a manual update check. The app also checks automatically at launch (silent unless a
// newer build exists); this button lets the user re-check on demand and always gives feedback -
// "Up to date (v…)", a download offer, or a note when the check couldn't reach GitHub. Installing is
// always the user's choice (offer, never force). Moved here from Help for the same reason as
// [ThemeSetting] - a stateful preference/action section, not how-to content.
@Composable
private fun UpdatesSection(
    info: SettingsUpdateInfo,
    actions: SettingsUpdateActions,
) {
    SettingsSection("Application updates") {
        TextButton(onClick = actions.onCheckForUpdates) { Text("Check for updates") }
        info.update?.let { available ->
            UpdateActions(available, info.updateDownload, actions.onDownloadUpdate, actions.onCancelUpdateDownload)
        }
        info.checkStatus?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
}

/** One clickable row that navigates to a whole other screen (Stats/Benchmarks/Help) - a chevron
 * marks it as "goes somewhere" rather than a toggle, matching Android's own Settings app.
 * `mergeDescendants = true` (issue #141) announces the label + subtitle as one TalkBack stop
 * ("Stats, Usage totals, storage, and download diagnostics, button") instead of two separate ones;
 * the chevron stays a `null` contentDescription since it is purely decorative next to already-labeled
 * text. */
@Composable
private fun NavigationRow(
    row: SettingsRow,
    onClick: () -> Unit,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
                .semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(row.label)
            Text(
                row.subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            Icons.Filled.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private const val PERCENT = 100f
