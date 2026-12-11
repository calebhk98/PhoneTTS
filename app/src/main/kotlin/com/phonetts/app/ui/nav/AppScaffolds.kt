package com.phonetts.app.ui.nav

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.DrawerState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.phonetts.app.Screen
import com.phonetts.app.ui.NavDrawerContent
import kotlinx.coroutines.launch
import com.phonetts.app.ui.theme.PhoneTtsLayout

@Composable
fun AppNavigationBar(current: Screen, onSelect: (Screen) -> Unit) {
    val activeDestination = current.parentBottomDestination()
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            BoxWithConstraints(Modifier.fillMaxWidth().navigationBarsPadding(), contentAlignment = Alignment.Center) {
                val destinations = BottomDestination.entries
                val labelStyle = MaterialTheme.typography.labelMedium
                val measurer = rememberTextMeasurer()
                val cellWidth = minOf(maxWidth, PhoneTtsLayout.contentMaxWidth) / destinations.size
                val labelFits = with(LocalDensity.current) {
                    destinations.all { measurer.measure(it.label, style = labelStyle).size.width.toDp() + 8.dp <= cellWidth }
                }
                Row(Modifier.widthIn(max = PhoneTtsLayout.contentMaxWidth).fillMaxWidth().selectableGroup()) {
                    destinations.forEach { destination ->
                        val selected = destination == activeDestination
                        val foreground = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                        Column(
                            modifier = Modifier.weight(1f)
                                .selectable(selected = selected, role = Role.Tab, onClick = { onSelect(destination.screen) })
                                .semantics { if (!labelFits) contentDescription = destination.label }
                                .heightIn(min = PhoneTtsLayout.touchTarget)
                                .padding(vertical = PhoneTtsLayout.tight),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Surface(
                                shape = MaterialTheme.shapes.medium,
                                color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                            ) {
                                Icon(
                                    destination.icon,
                                    contentDescription = null,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp).size(PhoneTtsLayout.iconSize),
                                    tint = foreground,
                                )
                            }
                            if (labelFits) Text(destination.label, style = labelStyle, color = foreground, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}

fun Screen.parentBottomDestination(): BottomDestination =
    when (this) {
        Screen.MAIN, Screen.ONBOARDING -> BottomDestination.HOME
        Screen.LIBRARY -> BottomDestination.LIBRARY
        Screen.VOICES, Screen.BROWSE, Screen.MANAGE, Screen.MIX, Screen.COMPARE -> BottomDestination.VOICES
        Screen.SETTINGS, Screen.STATS, Screen.BENCHMARK, Screen.HELP -> BottomDestination.SETTINGS
    }

internal val LocalOpenNavigation = staticCompositionLocalOf<(() -> Unit)?> { null }

@Composable
internal fun AppDrawer(
    drawer: DrawerState,
    screen: Screen,
    appVersion: String?,
    onNavigate: (Screen) -> Unit,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val open: () -> Unit = { scope.launch { drawer.open() } }
    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = drawer.isOpen,
        drawerContent = {
            NavDrawerContent(drawer, appVersion, screen) { target ->
                scope.launch { drawer.close() }
                onNavigate(target)
            }
        },
    ) {
        CompositionLocalProvider(LocalOpenNavigation provides open, content = content)
    }
}

@Composable
fun ScreenHeader(title: String, navigation: (@Composable () -> Unit)? = null) {
    val openNavigation = LocalOpenNavigation.current
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Box(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))) {
            Row(
                Modifier.align(Alignment.Center).widthIn(max = PhoneTtsLayout.contentMaxWidth).fillMaxWidth()
                    .heightIn(min = PhoneTtsLayout.toolbarMinHeight)
                    .padding(start = if (navigation == null && openNavigation == null) PhoneTtsLayout.margin else PhoneTtsLayout.tight, end = PhoneTtsLayout.margin),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                navigation?.invoke()
                if (navigation == null && openNavigation != null) NavigationMenuButton(openNavigation)
                Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                if (navigation != null && openNavigation != null) NavigationMenuButton(openNavigation)
            }
        }
    }
}

@Composable
private fun NavigationMenuButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(Icons.Filled.Menu, "Open navigation menu") }
}

@Composable
fun SimpleScaffold(title: String, onBack: (() -> Unit)? = null, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        val navigation: (@Composable () -> Unit)? = onBack?.let { goBack ->
            { IconButton(onClick = goBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }
        }
        ScreenHeader(title, navigation)
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Box(Modifier.widthIn(max = PhoneTtsLayout.contentMaxWidth).fillMaxSize()) { content() }
        }
    }
}
