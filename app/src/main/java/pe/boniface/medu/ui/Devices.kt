package pe.boniface.medu.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.material.icons.rounded.MoreVert
import pe.boniface.medu.data.Device
import pe.boniface.medu.ui.design.*
import pe.boniface.medu.data.DeviceKind
import pe.boniface.medu.data.Track

/** The Devices sheet; with a [track] it plays just that track on the device picked ("Play on…"). */
data class DevicePick(val track: Track? = null, val includeOutputs: Boolean = false, val palette: Palette? = null)

fun deviceIcon(d: Device): ImageVector = when {
    !d.online -> Icons.Rounded.Bedtime
    d.kind == DeviceKind.Phone -> Icons.Rounded.PhoneAndroid
    d.kind == DeviceKind.Computer -> Icons.Rounded.Computer
    d.kind == DeviceKind.Web -> Icons.Rounded.Language
    else -> Icons.Rounded.Devices
}

/** "Tum Hi Ho · Arijit Singh", "paused", "offline · last: Kesariya"… */
/** [songs]: what it plays is shown; for the other devices in the list only whether it plays. */
fun deviceLine(d: Device, songs: Boolean = true): String {
    val p = d.playing
    return when {
        p != null && !songs -> if (p.paused) "paused" else "playing"
        p != null -> listOf(p.track.title, p.track.artist).filter { it.isNotEmpty() }.joinToString(" · ") + if (p.paused) " · paused" else ""
        !d.online -> "offline"
        !d.controllable -> "can't be controlled"
        d.resume != null && songs -> "idle · last: ${d.resume.track.title}"
        else -> "idle"
    }
}

@Composable
fun DevicesSheet(pick: DevicePick, onDismiss: () -> Unit) {
    CompositionLocalProvider(LocalPalette provides (pick.palette ?: C.p)) {
        DevicesSheetBody(pick, onDismiss)
    }
}

@Composable
private fun DevicesSheetBody(pick: DevicePick, onDismiss: () -> Unit) {
    val a = LocalActions.current
    val target by a.player.target.collectAsStateWithLifecycle()
    val activeId by a.player.activeId.collectAsStateWithLifecycle()
    val feed by a.player.devices.collectAsStateWithLifecycle()
    var error by remember { mutableStateOf<String?>(null) }
    var forget by remember { mutableStateOf<Device?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    forget?.let { d ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { forget = null },
            containerColor = C.p.menu,
            title = { Text("Forget “${d.name}”?", color = C.p.text) },
            text = { Text("It leaves your device list until it signs in again.", color = C.p.textDim) },
            confirmButton = {
                androidx.compose.material3.TextButton(onClick = {
                    forget = null
                    scope.launch {
                        a.player.forget(d).onFailure { a.toast(it.message ?: "Couldn't forget ${d.name}") }
                            .onSuccess { a.toast("Forgot ${d.name}") }
                    }
                }) { Text("Forget", color = C.p.danger, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { forget = null }) { Text("Cancel", color = C.p.textDim) } },
        )
    }
    DisposableEffect(Unit) {
        a.player.watchClosely(true)
        onDispose { a.player.watchClosely(false) }
    }
    // A fresh list as the sheet opens; afterwards the devices socket (or polling) keeps it current.
    LaunchedEffect(Unit) {
        val failed = a.player.fetchDevices()
        error = if (failed != null && a.player.devices.value == null) failed.message ?: "Couldn't load your devices" else null
    }
    Sheet(onDismiss) {
        if (pick.includeOutputs) {
            val state by a.player.state.collectAsStateWithLifecycle()
            val list = feed?.devices
            val me = list?.firstOrNull { it.current }
            if (state.remote == null || me != null) {
                LocalAudioOutputs(active = state.remote == null) {
                    if (state.remote != null && me != null) a.pickDevice(me, list, null)
                    onDismiss()
                }
            } else {
                Dim("Loading this phone's outputs…", Modifier.padding(horizontal = Gutter, vertical = Space.m))
            }
        }
        DevicesContent(pick, feed?.devices, error, target?.id, activeId, onDismiss) { forget = it }
    }
}

/**
 * The Devices sheet's contents: [list] null while loading, [error] when that failed. The device
 * this phone follows ([targetId]), else the active one, else this phone is "Current device".
 */
@Composable
fun DevicesContent(
    pick: DevicePick, list: List<Device>?, error: String?, targetId: String?, activeId: String?,
    onDismiss: () -> Unit, onForget: (Device) -> Unit,
) {
    val a = LocalActions.current
    val playback by a.player.state.collectAsStateWithLifecycle()
    Text(
        if (pick.track != null) "Play “${pick.track.title}” on…" else if (pick.includeOutputs) "Other devices" else "Devices",
        color = C.p.text, style = Typo.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(horizontal = Gutter, vertical = Space.s),
    )
    when {
        list == null && error != null -> Dim(error, Modifier.padding(horizontal = Gutter, vertical = Space.m))
        list == null -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = C.p.accent, strokeWidth = 2.5.dp, modifier = Modifier.size(28.dp))
        }
        else -> {
            // The one player: the device this phone follows, else the active one, else this phone.
            val me = list.firstOrNull { it.current }
            val currentId = targetId ?: activeId?.takeIf { id -> list.any { it.id == id } } ?: me?.id
            val current = list.firstOrNull { it.id == currentId }
            // Spotify lists only devices you can use: an offline one stays only while it has something to continue.
            val others = list.filter { it.id != currentId && (!pick.includeOutputs || !it.current) && (it.online || it.current || it.resume != null) }
            if (current != null && (!pick.includeOutputs || !current.current)) {
                SubHeader("Current device")
                DeviceRow(
                    current, active = true,
                    volume = if (pick.includeOutputs && playback.remote?.device?.id == current.id)
                        ({ DestinationVolume(playback.remote) }) else null,
                ) { onDismiss() }
            }
            if (others.isNotEmpty()) SubHeader("Select another device")
            for (d in others) {
                DeviceRow(
                    d, active = false, songs = d.current,
                    onForget = if (pick.track == null && !d.online && !d.current) ({ onForget(d) }) else null,
                ) {
                    // A tap sends the music to that device, never brings its music here: an offline
                    // one says so (2026-12-21 a tap on the computer took its station to the phone).
                    if (!d.current && !d.online) a.toast("${d.name} is offline. Open MĒDU on it to play there")
                    else a.pickDevice(d, list, pick.track)
                    onDismiss()
                }
            }
            if (list.size <= 1) Dim(
                "Open MĒDU on another device signed in to the same account to play there.",
                Modifier.padding(horizontal = Gutter, vertical = Space.m),
            )
        }
    }
}

@Composable
private fun DeviceRow(d: Device, active: Boolean, songs: Boolean = true, volume: (@Composable () -> Unit)? = null, onForget: (() -> Unit)? = null, onClick: () -> Unit) {
    val usable = d.current || (d.online && d.controllable)
    ListRow(
        if (d.current) "This phone · ${d.name}" else d.name,
        Modifier.dimmed(!usable),
        height = RowHeight.media,
        subtitle = if (volume == null) deviceLine(d, songs) else null,
        supportingContent = volume,
        leading = {
            Box(
                Modifier.size(Leading.art).clip(CircleShape).background(if (active) C.p.accent.copy(alpha = 0.18f) else C.p.raised),
                contentAlignment = Alignment.Center,
            ) {
                if (active && d.playing?.paused == false) PlayingBars(true, C.p.accentInk)
                else Icon(deviceIcon(d), null, tint = if (active) C.p.accentInk else C.p.textDim, modifier = Modifier.size(Leading.icon))
            }
        },
        leadingGap = Space.m,
        titleColor = if (active) C.p.accentInk else C.p.text,
        titleStyle = Typo.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
        trailing = if (onForget == null) null else ({
            // The ⋮ ends the row on the icon-button edge, like every row's "…" (UI-SPEC V16).
            var open by remember { mutableStateOf(false) }
            Box {
                androidx.compose.material3.IconButton(onClick = { open = true }) {
                    Icon(androidx.compose.material.icons.Icons.Rounded.MoreVert, "More for ${d.name}", tint = C.p.textDim)
                }
                AppMenu(open, onDismiss = { open = false }) {
                    androidx.compose.material3.DropdownMenuItem(
                        text = { Text("Forget device", color = C.p.danger) },
                        onClick = { open = false; onForget() },
                    )
                }
            }
        }),
        endPadding = if (onForget != null) IconButtonEdge else Gutter,
        enabled = usable || active,
        onClick = onClick,
    )
}
