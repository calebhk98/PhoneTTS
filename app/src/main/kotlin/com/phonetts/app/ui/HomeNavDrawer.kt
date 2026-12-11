package com.phonetts.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DrawerState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.phonetts.app.Screen
import com.phonetts.app.ui.nav.BottomDestination
import com.phonetts.app.ui.nav.SettingsRow
import com.phonetts.app.ui.nav.parentBottomDestination
import com.phonetts.app.ui.theme.PhoneTtsLayout
import com.phonetts.app.ui.theme.SupportingText

@Composable
fun NavDrawerContent(drawerState: DrawerState, appVersion: String?, screen: Screen, onNavigate: (Screen) -> Unit) {
    ModalDrawerSheet(drawerState) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(PhoneTtsLayout.margin),
            verticalArrangement = Arrangement.spacedBy(PhoneTtsLayout.tight),
        ) {
            Text("PhoneTTS", style = MaterialTheme.typography.titleLarge)
            appVersion?.let { SupportingText("Version $it") }
            HorizontalDivider(Modifier.padding(vertical = PhoneTtsLayout.gap))
            BottomDestination.entries.forEach { destination ->
                NavigationDrawerItem(
                    label = { Text(destination.label) },
                    selected = destination == screen.parentBottomDestination(),
                    onClick = { onNavigate(destination.screen) },
                )
            }
            HorizontalDivider(Modifier.padding(vertical = PhoneTtsLayout.gap))
            SettingsRow.entries.forEach { row ->
                NavigationDrawerItem(label = { Text(row.label) }, selected = row.screen == screen, onClick = { onNavigate(row.screen) })
            }
        }
    }
}
