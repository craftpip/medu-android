package pe.boniface.medu.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
data class DevicePick(val track: Track? = null)

fun deviceIcon(d: Device): ImageVector = when {
    !d.online -> Icons.Rounded.Bedtime
    d.kind == DeviceKind.Phone -> Icons.Rounded.PhoneAndroid
    d.kind == DeviceKind.Computer -> Icons.Rounded.Computer
    d.kind == DeviceKind.Web -> Icons.Rounded.Language
    else -> Icons.Rounded.Devices
}

/** "Tum Hi Ho · Arijit Singh", "paused", "offline · last: Kesariya"… */
fun deviceLine(d: Device): String {
    val p = d.playing
    return when {
        p != null -> listOf(p.track.title, p.track.artist).filter { it.isNotEmpty() }.joinToString(" · ") + if (p.paused) " · paused" else ""
        !d.online -> "offline" + (d.resume?.let { " · last: ${it.track.title}" } ?: "")
        !d.controllable -> "can't be controlled"
        d.resume != null -> "idle · last: ${d.resume.track.title}"
        else -> "idle"
    }
}

@Composable
fun DevicesSheet(pick: DevicePick, onDismiss: () -> Unit) {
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
    Text(
        if (pick.track != null) "Play “${pick.track.title}” on…" else "Devices",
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
            val others = list.filter { it.id != currentId && (it.online || it.current || it.resume != null) }
            if (current != null) {
                SubHeader("Current device")
                DeviceRow(current, active = true) { onDismiss() }
            }
            if (others.isNotEmpty()) SubHeader("Select another device")
            for (d in others) {
                DeviceRow(
                    d, active = false,
                    action = when {
                        pick.track != null -> null
                        d.current -> "Play here" to { a.pickDevice(d, list, null); onDismiss() }
                        !d.online && d.resume != null -> "Continue here" to { a.continueHere(d, list); onDismiss() }
                        else -> null
                    },
                    onForget = if (pick.track == null && !d.online && !d.current) ({ onForget(d) }) else null,
                ) {
                    a.pickDevice(d, list, pick.track)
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
private fun DeviceRow(d: Device, active: Boolean, action: Pair<String, () -> Unit>? = null, onForget: (() -> Unit)? = null, onClick: () -> Unit) {
    val onContinue = action?.second
    val usable = d.current || (d.online && d.controllable)
    ListRow(
        if (d.current) "This phone · ${d.name}" else d.name,
        Modifier.dimmed(!usable && onContinue == null),
        subtitle = deviceLine(d),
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
        trailing = if (onContinue == null && onForget == null) null else ({
            if (onContinue != null) Row(
                Modifier.clip(RoundedCornerShape(16.dp)).background(C.p.accent).clickable(onClick = onContinue).padding(horizontal = Space.m, vertical = Space.s),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Space.xs),
            ) {
                Icon(Icons.Rounded.PlayArrow, null, tint = C.p.onAccent, modifier = Modifier.size(16.dp))
                Text(action!!.first, color = C.p.onAccent, style = Typo.labelLarge)
            }
            // The ⋮ ends the row on the icon-button edge, like every row's "…" (UI-SPEC V16).
            if (onForget != null) {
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
            }
        }),
        endPadding = if (onForget != null) IconButtonEdge else Gutter,
        enabled = usable || active,
        onClick = onClick,
    )
}
