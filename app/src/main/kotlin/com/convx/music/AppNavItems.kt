/**
 * Convx Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.convx.music

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import com.convx.music.constants.ListenTogetherInTopBarKey
import com.convx.music.constants.LocalOnlyModeKey
import com.convx.music.constants.HiddenNavigationRoutesKey
import com.convx.music.ui.screens.Screens
import com.convx.music.utils.rememberPreference

/** Whether the app runs on device files only. Provided once at the root; screens read this instead of the preference. */
val LocalLocalOnlyMode = androidx.compose.runtime.staticCompositionLocalOf { false }

/** Destinations shown by the app's navigation bars. */
@Stable
class AppNavItems(
    val listenTogetherInTopBar: Boolean,
    val localOnlyMode: Boolean,
    val navigationItems: List<Screens>,
    val floatingNavigationItems: List<Screens>,
)

@Composable
fun rememberAppNavItems(): AppNavItems {
    val (listenTogetherInTopBar) = rememberPreference(ListenTogetherInTopBarKey, defaultValue = true)
    // Read once here because both navigation bars use this preference.
    val (localOnlyMode) = rememberPreference(LocalOnlyModeKey, false)
    val (hiddenNavigationRoutes) = rememberPreference(HiddenNavigationRoutesKey, "")
    val hiddenRoutes = remember(hiddenNavigationRoutes) {
        hiddenNavigationRoutes.lineSequence().map(String::trim).filter(String::isNotEmpty).toSet()
    }
    val navigationItems = remember(listenTogetherInTopBar, localOnlyMode, hiddenRoutes) {
        val screens = Screens.mainScreens(localOnlyMode)
        val visible = if (listenTogetherInTopBar) {
            screens.filter { it != Screens.ListenTogether }
        } else {
            screens
        }
        // Home is the permanent escape hatch back to the main feed. Never allow
        // a stale/custom hidden-route preference to remove its house icon.
        visible.filter { it == Screens.Home || it == Screens.Search || it.route !in hiddenRoutes }
    }
    // Explore is only shown in the floating navigation bar, and is online-only.
    val floatingNavigationItems = remember(navigationItems, localOnlyMode, hiddenRoutes) {
        // Home is a permanent anchor: hiding the other tabs must never remove its house icon.
        val available = (listOf(Screens.Home) + navigationItems.filter { it != Screens.Home } +
            if (Screens.Explore.route !in hiddenRoutes) listOf(Screens.Explore) else emptyList()).distinct()
        val preferredOrder = listOf(Screens.Home, Screens.Favorites, Screens.Library, Screens.Explore, Screens.Search)
        preferredOrder.filter { it in available }
    }
    return remember(listenTogetherInTopBar, localOnlyMode, navigationItems, floatingNavigationItems) {
        AppNavItems(listenTogetherInTopBar, localOnlyMode, navigationItems, floatingNavigationItems)
    }
}
