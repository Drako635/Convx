/**
 * Convx Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.convx.music.ui.screens.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.convx.music.R
import com.convx.music.ui.component.IosPageSheet
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.convx.music.ui.component.SymbolIcon
import com.convx.music.ui.component.sf
import com.convx.music.ui.component.shapes.ContinuousRoundedRectangle
import com.convx.music.ui.ios.compat.HorizontalDivider
import com.convx.music.ui.ios.compat.Icon
import com.convx.music.ui.ios.compat.Text
import com.convx.music.ui.ios.foundation.IosColors
import com.convx.music.ui.ios.foundation.IosMetrics
import com.convx.music.ui.ios.foundation.IosTheme
import com.convx.music.ui.ios.foundation.iosRowPress

/** What a settings row does when tapped. */
sealed interface SettingsAction {
    data class Route(val route: String) : SettingsAction
    data object PlayerDesign : SettingsAction
    data object LyricsStyle : SettingsAction
    data object AppleMusicImport : SettingsAction
}

/** One row: a coloured glyph tile, a name, and where it goes. */
data class SettingsLink(
    val title: String,
    val icon: Int,
    val tint: IosColors.() -> Color,
    val action: SettingsAction,
    val subtitle: String? = null,
    /** Extra words people search with that are not in the title. */
    val keywords: String = "",
)

data class SettingsLinkGroup(val title: String?, val links: List<SettingsLink>)

/** A root category and the page it opens. */
data class SettingsHub(
    val id: String,
    val title: String,
    val icon: Int,
    val tint: IosColors.() -> Color,
    val groups: List<SettingsLinkGroup>,
) {
    val route get() = "settings/hub/$id"
    fun asLink() = SettingsLink(title, icon, tint, SettingsAction.Route(route))
}

private fun route(r: String) = SettingsAction.Route(r)

@Composable
private fun localizedSettingsText(value: String): String = when (value) {
    "Player & Lyrics" -> stringResource(R.string.settings_hub_player)
    "Playback & Audio" -> stringResource(R.string.settings_hub_playback)
    "Appearance" -> stringResource(R.string.settings_hub_appearance)
    "Accounts & Services" -> stringResource(R.string.settings_hub_accounts)
    "Asistente Kord" -> "Asistente Kord"
    "Listen Together" -> stringResource(R.string.listen_together)
    "Player" -> stringResource(R.string.settings_group_player)
    "Lyrics" -> stringResource(R.string.settings_group_lyrics)
    "Player design" -> stringResource(R.string.settings_player_design)
    "Controls & layout" -> stringResource(R.string.settings_controls_layout)
    "Player icons" -> stringResource(R.string.settings_player_icons)
    "Lyrics style" -> stringResource(R.string.settings_lyrics_style)
    "Lyrics effects" -> stringResource(R.string.settings_lyrics_effects)
    "Sound" -> stringResource(R.string.settings_group_sound)
    "Equalizer" -> stringResource(R.string.settings_equalizer)
    "Playback quality & behavior" -> stringResource(R.string.settings_playback_quality)
    "Song transitions" -> stringResource(R.string.settings_song_transitions)
    "Theme & colors" -> stringResource(R.string.settings_theme_colors)
    "Theme" -> stringResource(R.string.settings_theme)
    "Make your own" -> stringResource(R.string.settings_make_your_own)
    "Liquid Glass" -> stringResource(R.string.settings_liquid_glass)
    "App" -> stringResource(R.string.settings_group_app)
    "Font" -> stringResource(R.string.settings_font)
    "Layout & home" -> stringResource(R.string.settings_layout_home)
    "Home feed order" -> stringResource(R.string.settings_home_feed_order)
    "Accounts" -> stringResource(R.string.settings_group_accounts)
    "Card, Vinyl, Clover and Apple Music styles with live previews in Kord glass design" -> stringResource(R.string.settings_desc_player_design)
    "Thumbnail, mini player, buttons and badges" -> stringResource(R.string.settings_desc_controls_layout)
    "Choose the playback control icons" -> stringResource(R.string.settings_desc_player_icons)
    "Animated artwork behind the player" -> stringResource(R.string.settings_desc_canvas)
    "Animation, position, scrolling and swipe — live preview" -> stringResource(R.string.settings_desc_lyrics_style)
    "Style, fonts, size, glow and blur" -> stringResource(R.string.settings_desc_lyrics_effects)
    "Shape the sound" -> stringResource(R.string.settings_desc_equalizer)
    "Spatial sound, profiles and intensity" -> stringResource(R.string.settings_desc_immersive_audio)
    "Quality, normalization, silence skip, queue, autoplay and output" -> stringResource(R.string.settings_desc_playback_quality)
    "Crossfade, gapless and Automix" -> stringResource(R.string.settings_desc_song_transitions)
    "Accent, dark mode and pure black" -> stringResource(R.string.settings_desc_theme)
    "Design a theme from scratch" -> stringResource(R.string.settings_desc_make_your_own)
    "Blur, tint, highlights and lens" -> stringResource(R.string.settings_desc_liquid_glass)
    "App typeface" -> stringResource(R.string.settings_desc_font)
    "Language, default tab, density, home" -> stringResource(R.string.settings_desc_layout_home)
    "Arrange home sections" -> stringResource(R.string.settings_desc_home_feed_order)
    "Sign-in, sync and ListenBrainz" -> stringResource(R.string.settings_desc_youtube)
    "Connect and import playlists" -> stringResource(R.string.settings_desc_spotify)
    else -> value
}


/** The settings tree: root categories, the pages they open, and every destination under them. */
object SettingsHubs {
    val player = SettingsHub(
        "player", "Player & Lyrics", R.drawable.play, { systemPink },
        listOf(
            SettingsLinkGroup(
                "Player",
                listOf(
                    SettingsLink("Player design", R.drawable.play, { systemPink }, SettingsAction.PlayerDesign,
                        "Card, Vinyl, Clover, Apple Music — live previews", "theme layout background seek bar slider up next shadow volume bar"),
                    SettingsLink("Controls & layout", R.drawable.sliders, { systemIndigo }, route("settings/appearance/advanced"),
                        "Thumbnail, mini player, buttons and badges", "mini player comment button audio quality badge thumbnail"),
                    SettingsLink("Player icons", R.drawable.tune, { systemOrange }, route("settings/appearance/playericons"),
                        "Choose the playback control icons"),
                    SettingsLink("Canvas", R.drawable.canvas_art, { systemTeal }, route("settings/appearance/canvas"),
                        "Animated artwork behind the player", "video animated artwork"),
                ),
            ),
            SettingsLinkGroup(
                "Lyrics",
                listOf(
                    SettingsLink("Lyrics style", R.drawable.lyrics, { systemPink }, SettingsAction.LyricsStyle,
                        "Animation, position, scrolling and swipe — live preview", "animation karaoke word by word apple music position auto scroll swipe"),
                    SettingsLink("Lyrics effects", R.drawable.lyrics, { systemPink }, route("settings/lyrics"),
                        "Style, fonts, size, glow and blur", "flamingo font size glow blur apple music standard"),
                ),
            ),
        ),
    )

    val playback = SettingsHub(
        "playback", "Playback & Audio", R.drawable.equalizer, { systemRed },
        listOf(
            SettingsLinkGroup(
                "Sound",
                listOf(
                    SettingsLink("Equalizer", R.drawable.equalizer, { systemGreen }, route("settings/equalizer"), "Shape the sound", "eq bass treble"),
                    SettingsLink("Kord Immersive Audio", R.drawable.equalizer, { systemCyan }, route("settings/immersive_audio"), "Spatial sound, profiles and intensity", "spatial audio immersive 360 cinema sound"),
                    SettingsLink("Playback quality & behavior", R.drawable.tune, { systemBlue }, route("settings/player"),
                        "Quality, normalization, silence skip, queue, autoplay and output", "quality normalization loudness silence persistent queue autoplay similar shuffle repeat bluetooth cast chromecast mute"),
                    SettingsLink("Song transitions", R.drawable.shuffle, { systemPurple }, route("settings/song_transitions"),
                        "Crossfade, gapless and Automix", "crossfade gapless automix dj mixing"),
                ),
            ),
        ),
    )

    val appearance = SettingsHub(
        "appearance", "Appearance", R.drawable.palette, { systemPurple },
        listOf(
            SettingsLinkGroup(
                "Theme & colors",
                listOf(
                    SettingsLink("Theme", R.drawable.palette, { systemPurple }, route("settings/appearance/theme"), "Accent, dark mode and pure black", "dark light accent color"),
                    SettingsLink("Make your own", R.drawable.edit, { systemOrange }, route("settings/appearance/diy"), "Design a theme from scratch", "diy"),
                    SettingsLink("Liquid Glass", R.drawable.palette, { systemCyan }, route("settings/appearance/liquidglass"), "Blur, tint, highlights and lens", "glass blur"),
                ),
            ),
            SettingsLinkGroup(
                "App",
                listOf(
                    SettingsLink("Font", R.drawable.alphabet_cyrillic, { systemGray }, route("settings/appearance/font"), "App typeface"),
                    SettingsLink("Layout & home", R.drawable.sliders, { systemGreen }, route("settings/appearance"),
                        "Language, default tab, density, home", "language default tab density refresh rate"),
                    SettingsLink("Home feed order", R.drawable.sliders, { systemOrange }, route("settings/home_feed_order"), "Arrange home sections"),
                ),
            ),
        ),
    )

    val ai = SettingsHub(
        "ai", "Asistente Kord", R.drawable.chat_msg, { systemCyan },
        listOf(
            SettingsLinkGroup(
                "Inteligencia artificial",
                listOf(
                    SettingsLink("Hablar con Kord", R.drawable.chat_msg, { systemCyan }, route("kord_ai"),
                        "Asistente musical por chat y voz", "chat assistant voice music"),
                    SettingsLink("Configurar IA", R.drawable.tune, { systemBlue }, route("settings/ai"),
                        "Proveedor, modelo y traducción", "provider model groq gemini openrouter"),
                ),
            ),
        ),
    )

    val accounts = SettingsHub(
        "accounts", "Accounts & Services", R.drawable.account, { systemGreen },
        listOf(
            SettingsLinkGroup(
                "Accounts",
                listOf(
                    SettingsLink("YouTube Music", R.drawable.account, { systemRed }, route("settings/account"), "Sign-in, sync and ListenBrainz", "login youtube sync listenbrainz"),
                    SettingsLink("Spotify", R.drawable.spotify, { systemGreen }, route("settings/spotify"), "Connect and import playlists", "import"),
                ),
            ),
        ),
    )

    val all = listOf(player, playback, appearance, ai, accounts)

    fun byId(id: String?) = all.firstOrNull { it.id == id }
}

/** Which settings sheet is open; one app-wide slot so no two screens can each open their own. */
object SettingsSheets {
    var open by mutableStateOf<SettingsAction?>(null)
}

/** Runs a row's action: a page, or one of the sheets that open over the current screen. */
@Composable
fun rememberSettingsActionHandler(navController: NavController): (SettingsAction) -> Unit = { action ->
    when (action) {
        is SettingsAction.Route -> navController.navigate(action.route)
        SettingsAction.PlayerDesign, SettingsAction.LyricsStyle, SettingsAction.AppleMusicImport -> SettingsSheets.open = action
    }
}

/** Hosted once at the app root; shows whichever settings sheet is open. */
@Composable
fun SettingsSheetHost(navController: NavController) {
    val close = { SettingsSheets.open = null }
    when (SettingsSheets.open) {
        SettingsAction.PlayerDesign -> IosPageSheet(localizedSettingsText("Player design"), close) {
            PlayerDesignSheetContent(onMoreOptions = {
                close()
                navController.navigate("settings/appearance/playertheme")
            })
        }
        SettingsAction.LyricsStyle -> IosPageSheet(localizedSettingsText("Lyrics style"), close) { LyricsAnimationSheetContent() }
        SettingsAction.AppleMusicImport -> AppleMusicImportDialogHost(
            navController = navController,
            onCloseSheet = { SettingsSheets.open = null },
        )
        else -> Unit
    }
}

/** A category's page: its groups of rows, iOS inset-grouped. */
@Composable
fun SettingsHubScreen(navController: NavController, hub: SettingsHub) {
    val onAction = rememberSettingsActionHandler(navController)
    SettingsPage(navController = navController, title = localizedSettingsText(hub.title), horizontalPadding = 16.dp) {
        SettingsHubBody(hub, onAction)
    }
}

@Composable
fun ColumnScope.SettingsHubBody(hub: SettingsHub, onAction: (SettingsAction) -> Unit) {
    hub.groups.forEachIndexed { index, group ->
        if (index > 0) Spacer(Modifier.height(28.dp))
        SettingsLinkCard(group.title?.let { localizedSettingsText(it) }, group.links, onAction)
    }
}

@Composable
fun SettingsLinkCard(
    title: String?,
    links: List<SettingsLink>,
    onAction: (SettingsAction) -> Unit,
    trailing: (SettingsLink) -> String? = { null },
    selected: SettingsLink? = null,
) {
    Column(Modifier.fillMaxWidth()) {
        if (title != null) Text(
            localizedSettingsText(title),
            style = IosTheme.typography.footnote,
            fontWeight = FontWeight.SemiBold,
            color = IosTheme.colors.secondaryLabel,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
        )
        Column(
            Modifier
                .fillMaxWidth()
                .clip(ContinuousRoundedRectangle(IosMetrics.GroupedCornerRadius))
                .background(
                    Brush.linearGradient(
                        listOf(
                            IosTheme.tint.copy(alpha = 0.055f),
                            IosTheme.colors.secondarySystemGroupedBackground,
                            IosTheme.colors.secondarySystemGroupedBackground,
                        )
                    )
                )
                .border(
                    1.dp,
                    Brush.linearGradient(
                        listOf(
                            IosTheme.tint.copy(alpha = 0.30f),
                            IosTheme.colors.separator.copy(alpha = 0.75f),
                            IosTheme.tint.copy(alpha = 0.10f),
                        )
                    ),
                    ContinuousRoundedRectangle(IosMetrics.GroupedCornerRadius),
                ),
        ) {
            links.forEachIndexed { i, link ->
                if (i > 0) HorizontalDivider(
                    Modifier.padding(start = 58.dp),
                    color = IosTheme.colors.separator,
                    thickness = IosMetrics.SeparatorThickness,
                )
                SettingsLinkRow(link, trailing(link), selected == link) { onAction(link.action) }
            }
        }
    }
}

@Composable
fun SettingsLinkRow(link: SettingsLink, trailing: String?, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (selected) Modifier.background(IosTheme.colors.systemFill) else Modifier)
            .iosRowPress(onClick = onClick)
            .defaultMinSize(minHeight = 52.dp)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(30.dp)
                .clip(ContinuousRoundedRectangle(7.dp))
                .background(link.tint(IosTheme.colors)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(link.icon), null, tint = Color.White, modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(localizedSettingsText(link.title), style = IosTheme.typography.body, color = IosTheme.colors.label)
            if (link.subtitle != null) Text(
                link.subtitle,
                style = IosTheme.typography.footnote,
                color = IosTheme.colors.secondaryLabel,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (trailing != null) {
            Text(trailing, style = IosTheme.typography.body, color = IosTheme.colors.secondaryLabel, maxLines = 1)
            Spacer(Modifier.width(8.dp))
        }
        SymbolIcon(symbol = sf("chevron.right"), contentDescription = null, size = 14.dp, tint = IosTheme.colors.tertiaryLabel)
    }
}
