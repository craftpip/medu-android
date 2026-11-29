package pe.boniface.medu.ui

import pe.boniface.medu.ui.design.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.SpanStyle
import pe.boniface.medu.player.EchoHub
import pe.boniface.medu.player.EchoLive

private val Live = Color(0xFFE5484D)

/** 🔴 "Echo from Work PC · 42 ms", with a level meter, mute, volume and Leave; offers waiting for Listen / Ignore. */
@Composable
fun EchoBanners(modifier: Modifier = Modifier, inset: androidx.compose.ui.unit.Dp = 8.dp) {
    val live by EchoHub.live.collectAsStateWithLifecycle()
    val asking by EchoHub.asking.collectAsStateWithLifecycle()
    if (live.isEmpty() && asking.isEmpty()) return
    Column(modifier.fillMaxWidth().padding(horizontal = inset)) {
        for (a in asking) Card {
            Dot()
            Text("Echo from ${a.from}", color = C.p.text, style = Typo.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Pill("Ignore", C.p.raised, C.p.text) { EchoHub.ignore(a.stream) }
            Spacer(Modifier.width(6.dp))
            Pill("Listen", C.p.accent, C.p.onAccent) { EchoHub.listen(a.stream) }
        }
        for (l in live) LiveCard(l)
    }
}

@Composable
private fun LiveCard(l: EchoLive) {
    var open by remember { mutableStateOf(false) }
    Column(Modifier.padding(vertical = 3.dp).clip(RoundedCornerShape(14.dp)).background(C.p.raised).clickable { open = !open }) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Dot()
            Column(Modifier.weight(1f)) {
                val note = listOfNotNull(
                    if (l.connecting) "Connecting…" else null,
                    // A VPN routes even local traffic through its tunnel; let it through (split tunnelling / LAN access) for the direct path.
                    if (l.relayed) (if (l.vpn) "relayed: a VPN is on · allow local network in it" else "relayed · higher delay") else null,
                    if (l.bluetooth) "Bluetooth adds delay" else null,
                ).joinToString(" · ")
                // One line: the note rides after the name in dim text, so the card is compact and keeps
                // one height while live: "Connecting…" clearing doesn't move anything (UI-SPEC V10).
                Text(
                    buildAnnotatedString {
                        append("Echo from ${l.from}" + (l.latencyMs?.let { " · $it ms" } ?: ""))
                        if (note.isNotEmpty()) withStyle(SpanStyle(color = C.p.textDim)) { append(" · $note") }
                    },
                    color = C.p.text, style = Typo.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("echo-note"),
                )
                Meter(if (l.muted) 0f else l.level)
            }
            IconButton(onClick = { EchoHub.setMuted(l.stream, !l.muted) }) {
                Icon(if (l.muted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp, if (l.muted) "Unmute" else "Mute", tint = C.p.textDim)
            }
            Pill("Leave", Live.copy(alpha = 0.16f), Live) { EchoHub.leave(l.stream) }
            Spacer(Modifier.width(6.dp))
        }
        if (open) Slider(
            l.volume, { EchoHub.setVolume(l.stream, it) },
            colors = SliderDefaults.colors(thumbColor = C.p.accent, activeTrackColor = C.p.accent, inactiveTrackColor = C.p.track),
            modifier = Modifier.padding(horizontal = 14.dp).height(32.dp),
        )
    }
}

@Composable
private fun Card(content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(14.dp)).background(C.p.raised).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
private fun Dot() {
    Box(Modifier.padding(end = 10.dp).size(10.dp).clip(CircleShape).background(Live))
}

@Composable
private fun Meter(level: Float) {
    val shown by animateFloatAsState(level, tween(120), label = "echo-level")
    Box(Modifier.padding(top = 5.dp).fillMaxWidth(0.6f).height(3.dp).clip(RoundedCornerShape(2.dp)).background(C.p.track)) {
        Box(Modifier.fillMaxWidth(shown.coerceIn(0f, 1f)).height(3.dp).background(Live))
    }
}

@Composable
private fun Pill(text: String, bg: Color, fg: Color, onClick: () -> Unit) {
    Text(
        text, color = fg, style = Typo.labelLarge,
        modifier = Modifier.clip(RoundedCornerShape(14.dp)).background(bg).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp),
    )
}
