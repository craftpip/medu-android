package pe.boniface.medu.ui

import pe.boniface.medu.data.CROSSFADE_MAX
import pe.boniface.medu.data.humanSize
import pe.boniface.medu.data.libraryChoices
import pe.boniface.medu.data.sameLibrary
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.IconButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import pe.boniface.medu.BuildConfig
import pe.boniface.medu.data.defaultHome
import pe.boniface.medu.data.homeSectionTitle
import pe.boniface.medu.ui.design.*

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen() {
    val a = LocalActions.current
    val app = a.app
    val s by app.store.settings.collectAsStateWithLifecycle()
    val account = a.backend?.account
    val (libs, _) = load("libraries") { a.backend!!.libraries() }
    var confirmSignOut by remember { mutableStateOf(false) }
    var cacheInfo by remember { mutableStateOf(audioCacheSize(app.context)) }
    var confirmRemoveDownloads by remember { mutableStateOf(false) }
    val downloads by app.downloads.entries.collectAsStateWithLifecycle()
    val medu by app.medu.collectAsStateWithLifecycle()
    var renaming by remember { mutableStateOf(false) }

    // The library rows would push every group down when they arrive, so the page waits for them
    // (briefly; cached after the first visit) and shows them all at once (UI-SPEC V13).
    var waited by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(Unit) { kotlinx.coroutines.delay(HOME_SETTLE_MS); waited = true }
    Column(Modifier.fillMaxSize()) {
        TopBar("Settings", a.nav::back)
        if (libs is Load.Loading && !waited) return@Column Spinner()
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = Space.xxl + LocalChromePad.current).testTag("settings-list")) {
            Group("Account", first = true) {
                ListRow(
                    account?.userName.orEmpty(),
                    subtitle = listOfNotNull(
                        account?.serverName?.ifEmpty { null },
                        if (medu) "MĒDU Server" else null,
                        account?.server?.removePrefix("https://"),
                    ).joinToString(" · "),
                    leading = {
                        Box(Modifier.size(Leading.art).clip(CircleShape).background(C.p.accent), contentAlignment = Alignment.Center) {
                            Text(account?.userName?.take(1)?.uppercase().orEmpty(), color = C.p.onAccent, style = Typo.titleMedium)
                        }
                    },
                    leadingGap = Space.m,
                    titleStyle = Typo.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                )
                Action("Sign Out", danger = true) { confirmSignOut = true }
            }

            Group("Library", if (medu) "Each library keeps its own queue, mixes and playlists. Switching library hides them, never deletes them. All Libraries shows everything. Downloads always show."
                else "Each library keeps its own queue. Switching library hides it, never deletes it. Playlists and downloads always show.") {
                val options = libraryChoices((libs as? Load.Ready)?.value, s.libraryId, s.libraryName)
                options.forEach { (id, name) ->
                    Choice(name, sameLibrary(s.libraryId, id) && (s.libraryId == null) == (id == null)) {
                        if (s.libraryId != id) app.setLibrary(id, name)
                    }
                }
            }

            Group("Streaming", "Original plays your files untouched (including lossless). Lower bitrates ask the server to convert, saving mobile data.") {
                listOf("Original", "320 kbps", "192 kbps", "128 kbps").forEachIndexed { i, label ->
                    Choice(label, s.quality == i) { app.store.update { it.copy(quality = i) } }
                }
            }

            Group("Playback") {
                Toggle("Gain Normalization", "Turns loud tracks down using the loudness your server measured.", s.normalize) { v ->
                    app.store.update { it.copy(normalize = v) }
                }
                Label(if (s.crossfade <= 0) "Crossfade: Off" else "Crossfade: ${s.crossfade} s")
                androidx.compose.material3.Slider(
                    s.crossfade.toFloat(), { v -> app.store.update { it.copy(crossfade = Math.round(v).coerceIn(0, CROSSFADE_MAX)) } },
                    valueRange = 0f..CROSSFADE_MAX.toFloat(), steps = CROSSFADE_MAX - 1,
                    colors = androidx.compose.material3.SliderDefaults.colors(thumbColor = C.p.accent, activeTrackColor = C.p.accent, inactiveTrackColor = C.p.track),
                    modifier = Modifier.padding(horizontal = Gutter),
                )
            }

            Group("Devices", "Control music on your other devices from the Devices button in the player, and let them control this phone while MĒDU plays.") {
                Value("Device name", app.deviceName()) { renaming = true }
                Toggle("Let other devices control this phone", "Your computer, the web dashboard or another phone can play, pause and move music here.", s.allowRemote) { v ->
                    app.store.update { it.copy(allowRemote = v) }
                }
            }

            if (medu) Group(
                "MĒDU Echo",
                "Hear what your computer is playing, live, over your music. Works while MĒDU is open or playing; when the app is fully closed your computer shows this phone as offline.",
            ) {
                Label("Play Echo from my computers")
                Chips(listOf("Automatically", "Ask first", "Off"), s.echoMode) { i -> app.store.update { it.copy(echoMode = i) } }
                Label("Delay vs. smoothness")
                Chips(listOf("Lowest delay", "Balanced", "Smooth"), s.echoDelay) { i -> app.store.update { it.copy(echoDelay = i) } }
                Toggle("Save data", "Ask your computer for compressed audio. Used on mobile data anyway; on Wi-Fi it plays lossless.", s.echoSaveData) { v ->
                    app.store.update { it.copy(echoSaveData = v) }
                }
                Label("Echo volume")
                androidx.compose.material3.Slider(
                    s.echoVolume, { v -> app.store.update { it.copy(echoVolume = v) } },
                    colors = androidx.compose.material3.SliderDefaults.colors(thumbColor = C.p.accent, activeTrackColor = C.p.accent, inactiveTrackColor = C.p.track),
                    modifier = Modifier.padding(horizontal = Gutter),
                )
                ListRow(
                    "Send from this phone", Modifier.dimmed(true),
                    subtitle = "Streaming this phone's sound isn't supported on Android yet.", subtitleLines = 2,
                )
            }

            Group("Appearance") {
                Label("Theme")
                Chips(listOf("Auto", "Light", "Dark"), s.theme) { i -> app.store.update { it.copy(theme = i) } }
                Label("Accent colour")
                FlowRow(
                    Modifier.padding(horizontal = Gutter, vertical = Space.s),
                    horizontalArrangement = Arrangement.spacedBy(Space.m), verticalArrangement = Arrangement.spacedBy(Space.m),
                ) {
                    AccentOrder.forEach { i ->
                        val color = Accents[i]
                        Box(
                            Modifier.size(34.dp).clip(CircleShape).background(color)
                                .then(if (s.accent == i) Modifier.border(3.dp, C.p.text, CircleShape) else Modifier)
                                .clickable { app.store.update { it.copy(accent = i) } },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (s.accent == i) Icon(Icons.Rounded.Check, null, tint = C.p.onAccent, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }

            Group("Orbits", "Double-tap the cover in Now Playing to see the music. Based on AudiOrbits by Hexxon.") {
                OrbitsSettings(s.orbits) { f -> app.store.update { it.copy(orbits = f(it.orbits)) } }
            }

            Group("Home", "Choose which sections appear on Home. Use the arrows to change their order.") {
                s.home.forEachIndexed { i, section ->
                    HomeRow(
                        homeSectionTitle(section.id), section.shown,
                        canUp = i > 0, canDown = i < s.home.lastIndex,
                        onMove = { d -> app.store.update { it.copy(home = it.home.toMutableList().apply { add(i + d, removeAt(i)) }) } },
                        onToggle = { app.store.update { it.copy(home = it.home.toMutableList().apply { this[i] = section.copy(shown = !section.shown) }) } },
                    )
                }
                Action("Reset Home") { app.store.update { it.copy(home = defaultHome()) } }
            }

            Group("Offline", "Downloads keep the original file and play without a connection.") {
                Toggle("Force Offline", "Only show and play music you have downloaded.", s.offline) { v ->
                    app.store.update { it.copy(offline = v) }
                    Memo.clear()
                    a.toast(if (v) "Offline mode on" else "Back online")
                    if (v) a.nav.select(Tab.Home)
                }
                Value(
                    "Downloaded",
                    if (downloads.isEmpty()) "None" else "${downloads.size} ${if (downloads.size == 1) "track" else "tracks"} · ${humanSize(downloads.values.sumOf { it.bytes })}",
                ) { a.nav.go(Route.Downloads) }
                if (downloads.isNotEmpty()) Action("Remove All Downloads", danger = true) { confirmRemoveDownloads = true }
            }

            Group("Storage", "Played audio is kept on the phone (up to 1 GB) so replays don't use data.") {
                Value("Audio cache", cacheInfo)
                Action("Clear Image Cache") {
                    clearImageCache(app)
                    Memo.clear()
                    cacheInfo = audioCacheSize(app.context)
                    a.toast("Image cache cleared")
                }
            }

            Group("About") {
                Value("MĒDU for Android", BuildConfig.VERSION_NAME)
            }
        }
    }

    if (confirmRemoveDownloads) AlertDialog(
        onDismissRequest = { confirmRemoveDownloads = false },
        containerColor = C.p.menu,
        title = { Text("Remove all downloads?", color = C.p.text) },
        text = { Text("Every downloaded track is deleted from the phone. You can still stream them.", color = C.p.textDim) },
        confirmButton = {
            TextButton(onClick = {
                confirmRemoveDownloads = false
                app.downloads.remove(app.downloads.entries.value.keys)
                a.toast("Downloads removed")
            }) { Text("Remove", color = C.p.danger) }
        },
        dismissButton = { TextButton(onClick = { confirmRemoveDownloads = false }) { Text("Cancel", color = C.p.textDim) } },
    )

    if (renaming) {
        var name by remember { mutableStateOf(s.deviceName.orEmpty()) }
        AlertDialog(
            onDismissRequest = { renaming = false },
            containerColor = C.p.menu,
            title = { Text("Device name", color = C.p.text) },
            text = {
                androidx.compose.material3.OutlinedTextField(
                    name, { name = it.take(64) }, singleLine = true,
                    placeholder = { Text(pe.boniface.medu.api.JellyfinAuth.defaultDeviceName(), color = C.p.textFaint) },
                    shape = RoundedCornerShape(12.dp),
                    colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = C.p.accent, unfocusedBorderColor = C.p.border, cursorColor = C.p.accent,
                        focusedTextColor = C.p.text, unfocusedTextColor = C.p.text,
                    ),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    renaming = false
                    app.store.update { it.copy(deviceName = name.trim().ifEmpty { null }) }
                }) { Text("Save", color = C.p.accentInk, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel", color = C.p.textDim) } },
        )
    }

    if (confirmSignOut) AlertDialog(
        onDismissRequest = { confirmSignOut = false },
        containerColor = C.p.menu,
        title = { Text("Sign out?", color = C.p.text) },
        text = { Text("Playback stops and the queue is cleared.", color = C.p.textDim) },
        confirmButton = { TextButton(onClick = { confirmSignOut = false; app.signOut() }) { Text("Sign Out", color = C.p.danger) } },
        dismissButton = { TextButton(onClick = { confirmSignOut = false }) { Text("Cancel", color = C.p.textDim) } },
    )
}

private fun audioCacheSize(context: android.content.Context): String {
    val dir = context.cacheDir.resolve("audio")
    val bytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    return when {
        bytes > 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
        bytes > 1L shl 20 -> "%.0f MB".format(bytes / (1L shl 20).toDouble())
        else -> "%.0f KB".format(bytes / 1024.0)
    }
}

private fun clearImageCache(app: pe.boniface.medu.app.AppContainer) {
    coil.Coil.imageLoader(app.context).let {
        it.memoryCache?.clear()
        it.diskCache?.clear()
    }
}

/** A settings group: a header on the gutter, its rows, and an optional footnote. */
@Composable
private fun Group(title: String, footer: String? = null, first: Boolean = false, content: @Composable () -> Unit) {
    SectionHeader(title, first = first)
    content()
    if (footer != null) Footnote(footer, Modifier.padding(top = Space.xs))
}

/** A plain label above chips or a slider. */
@Composable
private fun Label(text: String) {
    Text(text, color = C.p.text, style = Typo.bodyLarge, modifier = Modifier.padding(start = Gutter, end = Gutter, top = Space.m, bottom = Space.xs))
}

@Composable
private fun Chips(labels: List<String>, selected: Int, onPick: (Int) -> Unit) {
    Row(Modifier.padding(horizontal = Gutter, vertical = Space.s), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        labels.forEachIndexed { i, label -> Chip(label, selected == i) { onPick(i) } }
    }
}

/** A row that does something ("Sign Out", "Reset Home"), in the accent or danger colour. */
@Composable
private fun Action(label: String, danger: Boolean = false, onClick: () -> Unit) {
    ListRow(label, titleColor = if (danger) C.p.danger else C.p.accentInk, onClick = onClick)
}

/** A setting and its current value on the right. */
@Composable
private fun Value(label: String, value: String, onClick: (() -> Unit)? = null) {
    // Capped and ellipsized: a long value never squeezes the label (UI-SPEC V14).
    ListRow(
        label,
        trailing = {
            Text(value, color = C.p.textDim, style = Typo.bodyMedium, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp))
        },
        onClick = onClick,
    )
}

@Composable
private fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
    ListRow(
        label,
        trailing = { if (selected) Icon(Icons.Rounded.Check, null, tint = C.p.accentInk, modifier = Modifier.size(Leading.icon)) },
        onClick = onClick,
    )
}

@Composable
private fun HomeRow(title: String, shown: Boolean, canUp: Boolean, canDown: Boolean, onMove: (Int) -> Unit, onToggle: () -> Unit) {
    ListRow(
        title,
        titleColor = if (shown) C.p.text else C.p.textDim,
        trailing = {
            IconButton(onClick = { onMove(-1) }, enabled = canUp) {
                Icon(Icons.Rounded.KeyboardArrowUp, "Move up", tint = if (canUp) C.p.textDim else C.p.textFaint.copy(alpha = 0.4f))
            }
            IconButton(onClick = { onMove(1) }, enabled = canDown) {
                Icon(Icons.Rounded.KeyboardArrowDown, "Move down", tint = if (canDown) C.p.textDim else C.p.textFaint.copy(alpha = 0.4f))
            }
            Spacer(Modifier.width(Space.xs))
            MeduSwitch(shown) { onToggle() }
        },
    )
}

@Composable
private fun Toggle(label: String, note: String, on: Boolean, onChange: (Boolean) -> Unit) {
    ListRow(label, subtitle = note, subtitleLines = 3, trailing = { MeduSwitch(on, onChange) }, onClick = { onChange(!on) })
}

@Composable
private fun MeduSwitch(on: Boolean, onChange: (Boolean) -> Unit) {
    Switch(
        on, onChange,
        colors = SwitchDefaults.colors(checkedTrackColor = C.p.accent, checkedThumbColor = C.p.onAccent, uncheckedTrackColor = C.p.raised, uncheckedBorderColor = C.p.border),
    )
}

/** Settings → Orbits: the desktop's options, compact. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OrbitsSettings(o: pe.boniface.medu.orbits.OrbitsPrefs, change: ((pe.boniface.medu.orbits.OrbitsPrefs) -> pe.boniface.medu.orbits.OrbitsPrefs) -> Unit) {
    Label("Colours")
    Chips(listOf("From the Cover", "Rainbow", "One Colour"), o.colors) { i -> change { it.copy(colors = i) } }
    if (o.colors == 2) FlowRow(
        Modifier.padding(horizontal = Gutter, vertical = Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.s), verticalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        AccentOrder.forEach { i ->
            Box(
                Modifier.size(28.dp).clip(CircleShape).background(Accents[i])
                    .then(if (o.color == i) Modifier.border(2.dp, C.p.text, CircleShape) else Modifier)
                    .clickable { change { it.copy(color = i) } },
            )
        }
    }
    Amount("Reaction to music", o.reaction, 0.25f..2f, percent(o.reaction)) { v -> change { it.copy(reaction = v) } }
    Amount("Brightness", o.brightness, 0.5f..1.5f, percent(o.brightness)) { v -> change { it.copy(brightness = v) } }
    Amount("Speed", o.speed, 0.25f..3f, percent(o.speed)) { v -> change { it.copy(speed = v) } }
    Amount("Rotation", o.rotation, 0f..5f, if (o.rotation < 0.05f) "Off" else percent(o.rotation)) { v ->
        change { it.copy(rotation = if (v < 0.05f) 0f else v) }
    }
    Toggle("Glow", "A soft light around the brightest parts.", o.glow) { v -> change { it.copy(glow = v) } }
    Label("Detail")
    Chips(listOf("Low", "Medium", "High"), o.detail) { i -> change { it.copy(detail = i) } }
    Label("Frame rate")
    Chips(listOf("30", "60", "120", "Display"), o.frameRate) { i -> change { it.copy(frameRate = i) } }
}

private fun percent(v: Float) = "${(v * 100).roundToInt()}%"

/** A setting with its value on the right and a slider under it. */
@Composable
private fun Amount(label: String, value: Float, range: ClosedFloatingPointRange<Float>, reading: String, onChange: (Float) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = Gutter, end = Gutter, top = Space.s), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = C.p.text, style = Typo.bodyLarge, modifier = Modifier.weight(1f))
        Text(reading, color = C.p.textDim, style = Typo.bodyMedium)
    }
    androidx.compose.material3.Slider(
        value.coerceIn(range.start, range.endInclusive), onChange, valueRange = range,
        colors = androidx.compose.material3.SliderDefaults.colors(thumbColor = C.p.accent, activeTrackColor = C.p.accent, inactiveTrackColor = C.p.track),
        modifier = Modifier.padding(horizontal = Gutter).height(36.dp),
    )
}
