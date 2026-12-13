package com.music.bitchord.desktop

import com.music.bitchord.ui.cursor.Switch
import com.music.bitchord.ui.screens.desktopTopScrollFade

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.bitchord.desktop.icons.DesktopIcons
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.integration_cloud
import com.music.bitchord.sharedui.resources.integration_key
import com.music.bitchord.sharedui.resources.integration_person
import com.music.bitchord.sharedui.resources.spotify_logo
import org.jetbrains.compose.resources.vectorResource
import kotlin.math.roundToInt

@Composable
internal fun DesktopIntegrationsPage(
    bottomScrollInset: Dp,
    youtubeSignedIn: Boolean,
    youtubeAccountName: String?,
    spotifyConnected: Boolean,
    onOpenYouTube: () -> Unit,
    onOpenSpotify: () -> Unit,
    onOpenLastfm: () -> Unit,
    onOpenListenBrainz: () -> Unit,
) {
    var editing by remember { mutableStateOf<IntegrationField?>(null) }

    DesktopIntegrationPage(DesktopSettingsPage.INTEGRATIONS.title, bottomScrollInset) {
        DesktopSettingsGroup {
            DesktopSettingsRow(
                title = if (youtubeSignedIn) youtubeAccountName ?: "YouTube Music" else "Not signed in",
                subtitle = if (youtubeSignedIn) "Manage YouTube Music accounts" else "Sign in with Google",
                icon = vectorResource(Res.drawable.integration_person),
                onClick = onOpenYouTube,
            )
        }
        PanelGroup(header = "Spotify", footer = "Sign in to load your playlists. Playback uses YouTube Music.") {
            DesktopSettingsRow(
                title = "Spotify",
                subtitle = if (spotifyConnected) "Connected" else "Connect your account",
                icon = vectorResource(Res.drawable.spotify_logo),
                onClick = onOpenSpotify,
            )
        }
        ScrobblingSection(onOpenLastfm, onOpenListenBrainz, onEdit = { editing = it })
    }
    editing?.let { field -> IntegrationFieldEditor(field, onDismiss = { editing = null }) }
}

@Composable
internal fun DesktopIntegrationPage(
    title: String,
    bottomScrollInset: Dp,
    content: @Composable () -> Unit,
) {
    val scrollState = rememberScrollState()
    DesktopSettingsPageFrame {
        Column(
            Modifier.weight(1f)
                .desktopTopScrollFade(scrollState)
                .verticalScroll(scrollState)
                .padding(bottom = bottomScrollInset + 24.dp),
        ) {
            DesktopSettingsPageTitle(title)
            content()
        }
    }
}

@Composable
private fun IntegrationFieldEditor(field: IntegrationField, onDismiss: () -> Unit) {
    DesktopTextValueDialog(
        title = field.title,
        message = field.message,
        initial = field.initial(),
        placeholder = field.placeholder,
        onSave = {
            field.onSave(it)
            onDismiss()
        },
        onDismiss = onDismiss,
    )
}

@Composable
private fun ScrobblingSection(
    onOpenLastfm: () -> Unit,
    onOpenListenBrainz: () -> Unit,
    onEdit: (IntegrationField) -> Unit,
) {
    val lastfmEnabled by DesktopScrobbleSettings.lastfmEnabled.collectAsState()
    val lastfmUser by DesktopScrobbleSettings.lastfmUsername.collectAsState()
    val lastfmSession by DesktopScrobbleSettings.lastfmSessionKey.collectAsState()
    val lbEnabled by DesktopScrobbleSettings.listenBrainzEnabled.collectAsState()
    val lbToken by DesktopScrobbleSettings.listenBrainzToken.collectAsState()
    val signedIn = lastfmSession.isNotBlank()

    PanelGroup(
        header = "Scrobbling",
        footer = "Scrobble your listens to Last.fm, ListenBrainz and your own server. Each one works on its own, so you can turn on several.",
    ) {
        PanelSwitchRow(
            title = "ListenBrainz",
            icon = vectorResource(Res.drawable.integration_cloud),
            subtitle = if (lbEnabled && lbToken.isNotBlank()) "Connected" else "Enter a token to enable",
            checked = lbEnabled,
            onCheckedChange = { checked ->
                if (checked && lbToken.isBlank()) onOpenListenBrainz()
                else DesktopScrobbleSettings.setListenBrainzEnabled(checked)
            },
            onClick = onOpenListenBrainz,
        )
        if (lbEnabled && lbToken.isNotBlank()) {
            IntegrationRule()
            val primaryOnly by DesktopScrobbleSettings.listenBrainzPrimaryArtistOnly.collectAsState()
            PanelSwitchRow(
                title = DesktopStrings["scrobble_primary_artist_only", "Only scrobble primary artist"],
                subtitle = DesktopStrings["scrobble_primary_artist_only_subtitle", "Use the first artist when a track credits multiple artists"],
                checked = primaryOnly,
                onCheckedChange = DesktopScrobbleSettings::setListenBrainzPrimaryArtistOnly,
            )
        }
        IntegrationRule()
        val customEnabled by DesktopScrobbleSettings.customEnabled.collectAsState()
        val customUrl by DesktopScrobbleSettings.customUrl.collectAsState()
        val customToken by DesktopScrobbleSettings.customToken.collectAsState()
        val editCustomUrl = {
            onEdit(
                IntegrationField(
                    title = "Custom server address",
                    message = "The full submit address of a ListenBrainz-compatible server, " +
                        "for example http://localhost:8787/1/submit-listens",
                    placeholder = "https://example.com/1/submit-listens",
                    initial = { DesktopScrobbleSettings.customUrl.value },
                    onSave = {
                        DesktopScrobbleSettings.setCustomUrl(it)
                        DesktopScrobbleSettings.setCustomEnabled(it.isNotBlank())
                    },
                ),
            )
        }
        PanelSwitchRow(
            title = "Custom server",
            icon = vectorResource(Res.drawable.integration_cloud),
            subtitle = if (customUrl.isNotBlank()) customUrl else "Enter an address to enable",
            checked = customEnabled,
            onCheckedChange = { checked ->
                if (checked && customUrl.isBlank()) editCustomUrl() else DesktopScrobbleSettings.setCustomEnabled(checked)
            },
            onClick = { editCustomUrl() },
        )
        if (customUrl.isNotBlank()) {
            IntegrationRule()
            PanelActionRow(
                title = "Custom server token",
                icon = vectorResource(Res.drawable.integration_key),
                subtitle = if (customToken.isNotBlank()) "Token saved" else "No token set",
                destructive = false,
                onClick = {
                    onEdit(
                        IntegrationField(
                            title = "Custom server token",
                            message = "Sent as an Authorization token with every listen. Leave empty if your server needs none.",
                            placeholder = "Token",
                            initial = { DesktopScrobbleSettings.customToken.value },
                            onSave = { DesktopScrobbleSettings.setCustomToken(it) },
                        ),
                    )
                },
            )
        }
        IntegrationRule()
        PanelSwitchRow(
            title = "Last.fm",
            icon = DesktopIcons.Settings.History,
            subtitle = when {
                !DesktopScrobbling.canSignInToLastFm -> "This build has no Last.fm API key"
                signedIn -> "Signed in as $lastfmUser"
                else -> "Tap to sign in"
            },
            checked = lastfmEnabled,
            enabled = DesktopScrobbling.canSignInToLastFm,
            onCheckedChange = { checked ->
                if (checked && !signedIn) onOpenLastfm() else DesktopScrobbleSettings.setLastfmEnabled(checked)
            },
            onClick = { if (signedIn) DesktopScrobbleSettings.signOutOfLastfm() else onOpenLastfm() },
        )
        if (lastfmEnabled && signedIn) {
            val scrobble by DesktopScrobbleSettings.lastfmScrobble.collectAsState()
            val nowPlaying by DesktopScrobbleSettings.lastfmNowPlaying.collectAsState()
            val primaryOnly by DesktopScrobbleSettings.lastfmPrimaryArtistOnly.collectAsState()
            IntegrationRule()
            PanelSwitchRow(
                title = DesktopStrings["scrobble_tracks", "Scrobble tracks"],
                subtitle = DesktopStrings["scrobble_tracks_subtitle", "Log plays to your Last.fm timeline"],
                checked = scrobble,
                onCheckedChange = DesktopScrobbleSettings::setLastfmScrobble,
            )
            IntegrationRule()
            PanelSwitchRow(
                title = DesktopStrings["scrobble_primary_artist_only", "Only scrobble primary artist"],
                subtitle = DesktopStrings["scrobble_primary_artist_only_subtitle", "Use the first artist when a track credits multiple artists"],
                checked = primaryOnly,
                onCheckedChange = DesktopScrobbleSettings::setLastfmPrimaryArtistOnly,
            )
            IntegrationRule()
            PanelSwitchRow(
                title = DesktopStrings["now_playing", "Now playing"],
                subtitle = DesktopStrings["lastfm_now_playing_subtitle", "Update Last.fm with what you are listening to"],
                checked = nowPlaying,
                onCheckedChange = DesktopScrobbleSettings::setLastfmNowPlaying,
            )
        }
    }

    if (lastfmEnabled && signedIn) {
        val minDuration by DesktopScrobbleSettings.minDuration.collectAsState()
        val delayPercent by DesktopScrobbleSettings.delayPercent.collectAsState()
        val delaySeconds by DesktopScrobbleSettings.delaySeconds.collectAsState()
        PanelGroup(header = "Scrobble timing") {
            PanelSliderRow(
                "Minimum song duration",
                "Shorter songs will not scrobble",
                "${minDuration}s",
                minDuration.toFloat(),
                15f..120f,
                20,
            ) { DesktopScrobbleSettings.setMinDuration(it.roundToInt()) }
            IntegrationRule()
            PanelSliderRow(
                "Scrobble delay",
                "How far into a song to scrobble it",
                "${(delayPercent * 100).roundToInt()}%",
                delayPercent,
                0.1f..1.0f,
                8,
            ) { DesktopScrobbleSettings.setDelayPercent(it) }
            IntegrationRule()
            PanelSliderRow(
                "Maximum delay",
                "Maximum scrobble delay in seconds",
                "${delaySeconds}s",
                delaySeconds.toFloat(),
                30f..300f,
                26,
            ) { DesktopScrobbleSettings.setDelaySeconds(it.roundToInt()) }
        }
    }
}

@Composable
private fun PanelGroup(
    header: String? = null,
    footer: String? = null,
    content: @Composable () -> Unit,
) {
    Spacer(Modifier.height(20.dp))
    DesktopSettingsGroup(title = header, footer = footer, content = content)
}

private class IntegrationField(
    val title: String,
    val message: String,
    val placeholder: String,
    val initial: () -> String,
    val onSave: (String) -> Unit,
)

@Composable
private fun PanelSwitchRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    onClick: (() -> Unit)? = null,
) {
    if (onClick == null) {
        DesktopSettingsRow(title, subtitle, icon = icon, enabled = enabled, checked = checked, onClick = { onCheckedChange(!checked) })
    } else {
        DesktopSettingsRow(title, subtitle, icon = icon, enabled = enabled, onClick = onClick) {
            DesktopSettingsSwitch(checked, onCheckedChange, enabled, label = title)
        }
    }
}

@Composable
private fun PanelActionRow(title: String, subtitle: String, icon: ImageVector, destructive: Boolean, onClick: () -> Unit) {
    if (!destructive) {
        DesktopSettingsRow(title, subtitle, icon = icon, onClick = onClick)
        return
    }
    Row(
        Modifier.fillMaxWidth().desktopRowClickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = DesktopDestructive, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, color = DesktopDestructive)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = DesktopSecondary)
        }
    }
}

@Composable
private fun PanelSliderRow(
    title: String,
    subtitle: String,
    readout: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    onValueChange: (Float) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = if (LocalDesktopPanelIsPage.current) 16.dp else 14.dp, vertical = 9.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, color = DesktopForeground)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = DesktopSecondary)
            }
            Text(readout, color = DesktopSecondary, style = MaterialTheme.typography.bodySmall)
        }
        DesktopBareSlider(
            value = value,
            onValueChange = onValueChange,
            valueRange = range,
            steps = steps,
            modifier = Modifier.fillMaxWidth().height(26.dp),
        )
    }
}

@Composable
private fun IntegrationRule() {
    DesktopSettingsDivider()
}
