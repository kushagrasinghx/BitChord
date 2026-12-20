package com.music.wavr.desktop.ui

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.wavr.desktop.audio.AudioFx
import com.music.wavr.desktop.services.MonthTaste
import com.music.wavr.desktop.services.TasteEval
import com.music.wavr.desktop.services.WindowsIntegration
import com.music.wavr.desktop.state.WavrAppState
import com.music.wavr.desktop.storage.DesktopPaths
import com.music.wavr.desktop.theme.WavrThemeTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Bridges the opt-in extras (EQ, connections, downloads, taste) to the app state without widening every screen's signature. */
object ExtrasHost {
    var app: WavrAppState? = null
    var tasteOn by mutableStateOf(false)
    var togetherOn by mutableStateOf(false)
}

@Composable
private fun Card(title: String, content: @Composable () -> Unit) {
    val colors = WavrThemeTokens.colors
    Column(
        Modifier.widthIn(max = 760.dp).fillMaxWidth().clip(RoundedCornerShape(22.dp)).glassFill()
            .border(1.dp, glassEdge(), RoundedCornerShape(22.dp)).padding(22.dp),
    ) {
        Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold, color = colors.textPrimary)
        Spacer(Modifier.height(14.dp))
        content()
    }
}

@Composable
private fun Toggle(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    val colors = WavrThemeTokens.colors
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
            Text(subtitle, fontSize = 11.sp, color = colors.textSecondary)
        }
        Switch(
            checked = checked, onCheckedChange = onChange,
            colors = SwitchDefaults.colors(checkedThumbColor = colors.onAccent, checkedTrackColor = colors.accent,
                uncheckedThumbColor = colors.textSecondary, uncheckedTrackColor = colors.pillBackground),
        )
    }
}

@Composable
private fun Pill(text: String, selected: Boolean, onClick: () -> Unit) {
    val colors = WavrThemeTokens.colors
    val shape = RoundedCornerShape(50)
    Text(
        text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
        color = if (selected) colors.onAccent else colors.textPrimary,
        modifier = Modifier.clip(shape).background(if (selected) colors.accent else colors.pillBackground)
            .border(1.dp, colors.divider, shape).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp),
    )
}

@Composable
private fun Field(label: String, value: String, onDone: (String) -> Unit, secret: Boolean = false) {
    val colors = WavrThemeTokens.colors
    var v by remember(value) { mutableStateOf(value) }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(label, fontSize = 11.sp, color = colors.textSecondary)
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(colors.pillBackground)
            .border(1.dp, colors.divider, RoundedCornerShape(10.dp)).padding(horizontal = 12.dp, vertical = 9.dp)) {
            BasicTextField(
                value = v, onValueChange = { v = it; onDone(it.trim()) }, singleLine = true,
                textStyle = TextStyle(fontSize = 13.sp, color = colors.textPrimary),
                cursorBrush = SolidColor(colors.accent),
                visualTransformation = if (secret) androidx.compose.ui.text.input.PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
            )
        }
    }
}

@Composable
private fun Action(text: String, onClick: () -> Unit) = Pill(text, false, onClick)

/** All the opt-in extras as Settings cards. Everything starts OFF. */
@Composable
fun ExtrasSettingsCards() {
    val app = ExtrasHost.app ?: return
    val ui by app.ui.collectAsState()
    val x = ui.settings.extras
    val colors = WavrThemeTokens.colors
    val status by app.connectionStatus.collectAsState()
    val dlMsg by app.downloads.message.collectAsState()
    val dlList by app.downloads.entries.collectAsState()
    val progress by app.downloads.progress.collectAsState()
    var lfmToken by remember { mutableStateOf<String?>(null) }
    var lfmMsg by remember { mutableStateOf("") }
    val note = if (WindowsIntegration.isWindows) "" else "  (Windows only; no effect on this OS)"

    Card("Equalizer") {
        Toggle("Equalizer", "10-band, applied inside mpv to both decks. Off by default.", x.eqEnabled) { on -> app.updateExtras { it.copy(eqEnabled = on) } }
        if (x.eqEnabled) {
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                AudioFx.PRESETS.forEach { (name, g) -> Pill(name, x.eqPreset == name) { app.updateExtras { it.copy(eqPreset = name, eqGains = g) } } }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                AudioFx.BANDS.forEachIndexed { i, f ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                        Text("%+.0f".format(x.eqGains.getOrElse(i) { 0f }), fontSize = 10.sp, color = colors.textSecondary)
                        Box(Modifier.height(130.dp), contentAlignment = Alignment.Center) {
                            VBand(
                                value = x.eqGains.getOrElse(i) { 0f },
                                onChange = { nv ->
                                    app.updateExtras { e -> e.copy(eqPreset = "Custom", eqGains = e.eqGains.toMutableList().also { l -> l[i] = nv.coerceIn(-AudioFx.MAX_DB, AudioFx.MAX_DB) }) }
                                },
                            )
                        }
                        Text(if (f >= 1000) "${(f / 1000).toString().removeSuffix(".0")}k" else f.toInt().toString(), fontSize = 10.sp, color = colors.textTertiary)
                    }
                }
            }
        }
    }

    Card("Playback extras") {
        Text("Speed", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
        Spacer(Modifier.height(6.dp))
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(0.75f, 1f, 1.25f, 1.5f, 2f).forEach { sp -> Pill("${sp}x", x.speed == sp) { app.updateExtras { it.copy(speed = sp) } } }
        }
        Toggle("Normalise loudness", "Evens out quiet and loud tracks (dynaudnorm)", x.normalize) { on -> app.updateExtras { it.copy(normalize = on) } }
        Toggle("Mono downmix", "Left and right mixed to one", x.monoDownmix) { on -> app.updateExtras { it.copy(monoDownmix = on) } }
        Toggle("Skip silence", "Cuts long silent gaps", x.skipSilence) { on -> app.updateExtras { it.copy(skipSilence = on) } }
    }

    Card("Scrobbling") {
        Toggle("Scrobble plays", "Sends now-playing and finished plays (50% or 4 min) to the services below", x.scrobbleEnabled) { on -> app.updateExtras { it.copy(scrobbleEnabled = on) } }
        if (x.scrobbleEnabled) {
            Text("ListenBrainz", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
            Field("User token (listenbrainz.org/settings)", x.listenbrainzToken, { t -> app.updateExtras { it.copy(listenbrainzToken = t) } }, secret = true)
            Spacer(Modifier.height(8.dp))
            Text("Last.fm", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
            Field("API key (free, last.fm/api/account/create)", x.lastfmApiKey, { t -> app.updateExtras { it.copy(lastfmApiKey = t) } })
            Field("Shared secret", x.lastfmApiSecret, { t -> app.updateExtras { it.copy(lastfmApiSecret = t) } }, secret = true)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                Action(if (x.lastfmSession.isBlank()) "Connect Last.fm" else "Reconnect Last.fm") {
                    app.runBg { runCatching { app.connections.lastfm.beginAuth(x.lastfmApiKey, x.lastfmApiSecret) }
                        .onSuccess { (tok, url) -> lfmToken = tok; lfmMsg = "Approve in the browser, then press Finish."; runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI(url)) } }
                        .onFailure { lfmMsg = it.message ?: "failed" } }
                }
                if (lfmToken != null) Action("Finish") {
                    val tok = lfmToken!!
                    app.runBg { runCatching { app.connections.lastfm.finishAuth(x.lastfmApiKey, x.lastfmApiSecret, tok) }
                        .onSuccess { sk -> app.updateExtras { it.copy(lastfmSession = sk) }; lfmMsg = "Last.fm connected"; lfmToken = null }
                        .onFailure { lfmMsg = it.message ?: "failed" } }
                }
            }
            if (lfmMsg.isNotBlank()) Text(lfmMsg, fontSize = 11.sp, color = colors.textSecondary, modifier = Modifier.padding(top = 4.dp))
            if (status.isNotBlank()) Text(status, fontSize = 11.sp, color = colors.textSecondary)
        }
    }

    Card("Discord Rich Presence") {
        Toggle("Show what I'm listening to", "Needs the Discord desktop app running. Off by default.", x.discordEnabled) { on -> app.updateExtras { it.copy(discordEnabled = on) } }
        if (x.discordEnabled) Field("Discord application ID (blank = default)", x.discordAppId, { t -> app.updateExtras { it.copy(discordAppId = t) } })
    }

    Card("Windows integration") {
        Toggle("Global media keys + hotkeys", "Play/pause, next, previous, stop; Ctrl+Alt+Space / ← / →$note", x.mediaKeys) { on -> app.updateExtras { it.copy(mediaKeys = on) } }
        Toggle("Open when I sign in", "Adds wavr to the Windows startup list$note", x.autostart) { on -> app.setAutostart(on) }
        Toggle("Keep PC awake while playing", "Stops sleep during listening$note", x.keepAwake) { on -> app.updateExtras { it.copy(keepAwake = on) } }
    }

    Card("Downloads") {
        Field("Folder (blank = Music/wavr)", x.downloadsDir, { t -> app.updateExtras { it.copy(downloadsDir = t) } })
        Toggle("Save synced lyrics", "Keeps the synced lyrics (with word timing) so they show offline, and writes an .lrc beside the file", x.downloadLyrics) { on -> app.updateExtras { it.copy(downloadLyrics = on) } }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 6.dp)) {
            Action("Download current song") { ui.let { _ -> app.player.state.value.currentTrack?.let(app::downloadSong) } }
            Action("Download all liked songs") { app.downloadAllLiked() }
        }
        if (dlMsg.isNotBlank()) Text(dlMsg, fontSize = 11.sp, color = colors.textSecondary)
        progress.forEach { (id, p) -> Text("$id  ${(p * 100).toInt()}%", fontSize = 11.sp, color = colors.textSecondary) }
        dlList.takeLast(30).reversed().forEach { e ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("${e.title}  ·  ${e.artist}" + if (e.lrcPath != null) "  ·  lyrics" else "", fontSize = 12.sp, color = colors.textPrimary, modifier = Modifier.weight(1f), maxLines = 1)
                Text("Remove", fontSize = 11.sp, color = colors.textSecondary, modifier = Modifier.clickable { app.downloads.delete(e.videoId) }.padding(6.dp))
            }
        }
    }

    Card("Window & display") {
        Text("Zoom", fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = colors.textPrimary)
        Spacer(Modifier.height(6.dp))
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(85, 100, 115, 130, 150).forEach { z -> Pill("$z%", x.uiZoomPercent == z) { app.updateExtras { it.copy(uiZoomPercent = z) } } }
        }
        Toggle("SponsorBlock", "Skips non-music parts (intros, sponsor reads, off-topic) when the community has marked them", x.sponsorBlock) { on -> app.updateExtras { it.copy(sponsorBlock = on) } }
        Toggle("System tray icon", "Tray menu with play/pause, next, previous. Closing the window hides to tray.", x.trayEnabled) { on -> app.updateExtras { it.copy(trayEnabled = on) } }
        Toggle("Song change notifications", "Desktop notification when a new track starts (needs the tray icon)", x.notifyOnTrack) { on -> app.updateExtras { it.copy(notifyOnTrack = on) } }
        Toggle("Mini player", "Small always-on-top window with the current song and controls", x.miniPlayer) { on -> app.updateExtras { it.copy(miniPlayer = on) } }
        Toggle("Windows media overlay (SMTC)", "Shows the song in the Windows volume / lock-screen media panel and answers its buttons$note", x.smtc) { on -> app.updateExtras { it.copy(smtc = on) } }
        Toggle("Mica window backdrop (Windows 11)", "Applies the Windows 11 Mica material to the window frame$note", x.micaBackdrop) { on -> app.updateExtras { it.copy(micaBackdrop = on) } }
    }

    Card("Listen Together") {
        Toggle("Listen Together", "Opt-in. Adds a sidebar tab to host or join a room and listen in sync (same relay as the Android app).", x.togetherEnabled) { on -> app.updateExtras { it.copy(togetherEnabled = on) } }
    }

    Card("Taste Evaluation") {
        Toggle("Taste Evaluation", "Opt-in. Logs finished plays on this PC only and adds a Taste tab to the sidebar showing how your genres, artists and moods changed month to month.", x.tasteEnabled) { on -> app.updateExtras { it.copy(tasteEnabled = on) } }
    }
}

@Composable
private fun VBand(value: Float, onChange: (Float) -> Unit) {
    val colors = WavrThemeTokens.colors
    val h = 130.dp
    var heightPx by remember { mutableStateOf(1f) }
    fun at(y: Float) = ((0.5f - y / heightPx) * 2f * AudioFx.MAX_DB).coerceIn(-AudioFx.MAX_DB, AudioFx.MAX_DB)
    Box(
        Modifier.height(h).width(28.dp)
            .onSizeChanged { heightPx = it.height.toFloat().coerceAtLeast(1f) }
            .pointerInput(Unit) { detectTapGestures { onChange(at(it.y).let { v -> Math.round(v).toFloat() }) } }
            .pointerInput(Unit) { detectVerticalDragGestures { change, _ -> change.consume(); onChange(Math.round(at(change.position.y)).toFloat()) } },
        contentAlignment = Alignment.TopCenter,
    ) {
        Box(Modifier.align(Alignment.Center).width(4.dp).fillMaxHeight().clip(RoundedCornerShape(2.dp)).background(colors.divider))
        val frac = 0.5f - value / (2f * AudioFx.MAX_DB) // 0 = top
        Box(Modifier.align(Alignment.TopCenter).offset(y = h * frac - 7.dp).size(14.dp).clip(androidx.compose.foundation.shape.CircleShape).background(colors.accent))
    }
}

private val bars = listOf(Color(0xFFD8B26A), Color(0xFFB8864A), Color(0xFF8FAF9A), Color(0xFF6F9BB5), Color(0xFFC9806B), Color(0xFFA3A3A3))

@Composable
fun TasteScreen() {
    val app = ExtrasHost.app
    val colors = WavrThemeTokens.colors
    var data by remember { mutableStateOf<List<MonthTaste>?>(null) }
    LaunchedEffect(Unit) {
        if (app != null) data = withContext(Dispatchers.IO) { TasteEval(app.playLog, DesktopPaths.dataDir).evaluate() }
    }
    val d = data
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 36.dp, end = 36.dp, top = 12.dp, bottom = 100.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(18.dp)) {
        if (d == null) item { Text("Reading your plays…", color = colors.textSecondary) }
        else if (d.isEmpty()) item {
            Card("Taste Evaluation") { Text("Nothing logged yet. Plays are counted once you've listened to half a song; come back after a few days of listening.", fontSize = 13.sp, color = colors.textSecondary) }
        } else {
            item {
                val first = d.first(); val last = d.last()
                Card("How your taste moved") {
                    Text("${d.sumOf { it.plays }} plays across ${d.size} month(s).", fontSize = 13.sp, color = colors.textPrimary)
                    if (d.size > 1) Text(
                        "Top genre went from ${first.genres.firstOrNull { it.first != "Unclassified" }?.first ?: "?"} (${first.label}) to ${last.genres.firstOrNull { it.first != "Unclassified" }?.first ?: "?"} (${last.label}). Mood shifted from ${first.moods.firstOrNull()?.first ?: "?"} to ${last.moods.firstOrNull()?.first ?: "?"}.",
                        fontSize = 12.sp, color = colors.textSecondary, modifier = Modifier.padding(top = 6.dp))
                }
            }
            items(d.reversed()) { m ->
                Card(m.label + "  ·  ${m.plays} plays") {
                    Row(Modifier.fillMaxWidth().height(14.dp).clip(RoundedCornerShape(7.dp))) {
                        val tot = m.genres.sumOf { it.second }.coerceAtLeast(1)
                        m.genres.forEachIndexed { i, (_, c) -> Box(Modifier.weight(c.toFloat() / tot).fillMaxSize().background(bars[i % bars.size])) }
                    }
                    Spacer(Modifier.height(8.dp))
                    androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        m.genres.forEachIndexed { i, (g, c) ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.height(8.dp).widthIn(min = 8.dp, max = 8.dp).clip(RoundedCornerShape(4.dp)).background(bars[i % bars.size]))
                                Text("  $g $c", fontSize = 11.sp, color = colors.textSecondary)
                            }
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Text("Top artists: " + m.artists.joinToString(", ") { "${it.first} (${it.second})" }, fontSize = 12.sp, color = colors.textPrimary)
                    Spacer(Modifier.height(4.dp))
                    val tot = m.moods.sumOf { it.second }.coerceAtLeast(1)
                    Text("Moods: " + m.moods.joinToString("  ·  ") { "${it.first} ${it.second * 100 / tot}%" }, fontSize = 12.sp, color = colors.textSecondary)
                }
            }
        }
    }
}

@Composable
fun TogetherScreen() {
    val app = ExtrasHost.app ?: return
    val colors = WavrThemeTokens.colors
    val st by app.together.state.collectAsState()
    var code by remember { mutableStateOf("") }
    var server by remember(st.server) { mutableStateOf(st.server) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 36.dp, end = 36.dp, top = 12.dp, bottom = 100.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(18.dp)) {
        item {
            Card(if (st.role == com.music.wavr.desktop.party.ListenTogether.Role.NONE) "Start or join a room" else "Room ${st.code}") {
                Text(st.status, fontSize = 12.sp, color = colors.textSecondary)
                Spacer(Modifier.height(10.dp))
                if (st.role == com.music.wavr.desktop.party.ListenTogether.Role.NONE) {
                    Field("Relay server", server, { server = it })
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 6.dp)) {
                        Action("Host a room") { app.together.create(server.ifBlank { st.server }, 5) }
                    }
                    Field("Room code", code, { code = it })
                    Action("Join room") { app.together.join(server.ifBlank { st.server }, code) }
                } else {
                    if (st.nowPlaying.isNotBlank()) Text("Now: ${st.nowPlaying}", fontSize = 13.sp, color = colors.textPrimary)
                    Text(if (st.role == com.music.wavr.desktop.party.ListenTogether.Role.HOST) "You are the host: what you play is shared." else "You are following the host.", fontSize = 12.sp, color = colors.textSecondary, modifier = Modifier.padding(vertical = 6.dp))
                    Action("Leave room") { app.together.leave() }
                }
            }
        }
        if (st.members.isNotEmpty()) item {
            Card("Listeners (${st.members.size}/${st.maxMembers})") {
                st.members.forEach { m ->
                    Text(m.displayName + if (m.isHost) "  ·  host" else "", fontSize = 13.sp, color = colors.textPrimary, modifier = Modifier.padding(vertical = 3.dp))
                }
            }
        }
    }
}

@Composable
fun MiniPlayer(title: String, artist: String, playing: Boolean, onPrev: () -> Unit, onPlay: () -> Unit, onNext: () -> Unit) {
    val colors = WavrThemeTokens.colors
    Column(Modifier.fillMaxSize().background(colors.background).padding(16.dp), verticalArrangement = Arrangement.Center) {
        Text(title, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = colors.textPrimary, maxLines = 1)
        Text(artist, fontSize = 12.sp, color = colors.textSecondary, maxLines = 1)
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Pill("Prev", false, onPrev); Pill(if (playing) "Pause" else "Play", true, onPlay); Pill("Next", false, onNext)
        }
    }
}
