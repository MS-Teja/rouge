package com.zerobuffer.cast.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zerobuffer.cast.data.*
import com.zerobuffer.cast.playback.QueueItem
import com.zerobuffer.cast.protocol.*
import com.zerobuffer.cast.tv.CastTarget
import com.zerobuffer.cast.util.formatTime
import kotlinx.coroutines.launch
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import com.zerobuffer.cast.BuildConfig

@Composable
fun SettingsScreen(vm: MainViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val tv by vm.discovery.selected.collectAsStateWithLifecycle()
    val online by vm.companion.connected.collectAsStateWithLifecycle()
    val adOn by vm.adBlocker.enabled.collectAsStateWithLifecycle()
    val allowed by vm.adBlocker.allowedSites.collectAsStateWithLifecycle()
    val domains by vm.adBlocker.domainCount.collectAsStateWithLifecycle()
    val web = LocalUriHandler.current

    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(bottom = LocalBottom.current + 24.dp)) {
        Box(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) { RoundButton(Glyph.Back, "Back", onClick = vm::back) }
        LargeTitle("Settings")
        Group("TV") {
            GroupRow(tv?.name ?: "No TV yet", detail = if (tv == null) "Tap to look for it" else if (online) "Connected" else "Not answering", onClick = { vm.show(Sheet.Tvs) }) {
                Icon(Glyph.Forward, null, Modifier.size(16.dp), tint = Ink.Faint)
            }
        }
        Group("Playing") {
            GroupRow("Play one after another", "The next video in the queue starts 10 seconds after one ends") {
                Toggle(settings.autoPlayNext, "Play one after another") { on -> vm.updateSettings { it.copy(autoPlayNext = on) } }
            }
        }
        Group("Browsing", note = "%,d ad and tracker addresses, renewed every week.".format(domains)) {
            GroupRow("Block ads and pop-ups") { Toggle(adOn, "Block ads and pop-ups") { vm.adBlocker.setEnabled(it) } }
            allowed.sorted().forEach { site ->
                Hairline()
                GroupRow(site, "Ads are allowed here") { WordButton("Block") { vm.adBlocker.setAllowed(site, false) } }
            }
        }

        var key by remember(settings.openSubtitlesApiKey) { mutableStateOf(TextFieldValue(settings.openSubtitlesApiKey)) }
        var user by remember(settings.openSubtitlesUsername) { mutableStateOf(TextFieldValue(settings.openSubtitlesUsername)) }
        var pass by remember(settings.openSubtitlesPassword) { mutableStateOf(TextFieldValue(settings.openSubtitlesPassword)) }
        var langs by remember(settings.subtitleLanguages) { mutableStateOf(TextFieldValue(settings.subtitleLanguages)) }
        val changed = key.text != settings.openSubtitlesApiKey || user.text != settings.openSubtitlesUsername || pass.text != settings.openSubtitlesPassword || langs.text != settings.subtitleLanguages
        Group("Subtitles from OpenSubtitles.com", note = "Searching needs a free account there. Open your profile, choose API consumers, make a key and paste it here.") {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(key, { key = it }, "Key", keyboard = KeyboardOptions(keyboardType = KeyboardType.Password), show = PasswordVisualTransformation())
                Field(user, { user = it }, "Username, for more downloads a day")
                Field(pass, { pass = it }, "Password", keyboard = KeyboardOptions(keyboardType = KeyboardType.Password), show = PasswordVisualTransformation())
                Field(langs, { langs = it }, "Languages, like en,hi,te")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill("Save", Modifier.weight(1f), main = true, enabled = changed) {
                        vm.updateSettings {
                            it.copy(openSubtitlesApiKey = key.text.trim(), openSubtitlesUsername = user.text.trim(), openSubtitlesPassword = pass.text, subtitleLanguages = langs.text.trim().ifBlank { "en" })
                        }
                    }
                    Pill("Get a key", Modifier.weight(1f)) { web.openUri("https://www.opensubtitles.com/en/consumers") }
                }
            }
        }
        Text(
            "Rouge ${BuildConfig.VERSION_NAME}\nAd list: StevenBlack/hosts (MIT). Typeface: Outfit (OFL). Services with copy protection, like Netflix, can't be played from here.",
            Modifier.padding(horizontal = 36.dp, vertical = 12.dp), style = Type.Small, color = Ink.Faint,
        )
    }
}
