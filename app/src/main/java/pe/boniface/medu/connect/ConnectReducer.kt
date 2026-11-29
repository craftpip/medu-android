package pe.boniface.medu.connect

import pe.boniface.medu.data.Device
import pe.boniface.medu.data.DeviceList

/*
 * One player per account (medu-server plans/one-player.md, "Clients"): which device this phone
 * shows and controls. A pure reducer, so every sequence of pushes, polls, picks and timeouts can
 * be tested on the JVM; [ConnectManager] runs the effects. The rule is the desktop's
 * `follow_target` (~/space/medu/src/party.rs) plus an explicit pending transfer instead of timed
 * pins.
 */

/** What this phone shows and controls. */
sealed interface Mode {
    /** This phone's own player. */
    data object Local : Mode

    /**
     * Another device. [picked]: the user chose it in the picker and nothing else is active, so it
     * stays followed even while idle (the desktop's "keep a device the user picked").
     */
    data class Following(val deviceId: String, val picked: Boolean = false) : Mode
}

/**
 * A move the user asked for in the picker, held until the server's active device confirms it.
 * [to] is the device the music moves to, null for this phone ("Play here"); [from] the server's
 * active device when the user picked.
 */
data class PendingTransfer(val to: String?, val from: String?, val sinceMs: Long)

/** How long a [PendingTransfer] waits for the server to make its target active before it is given up. */
const val TRANSFER_TIMEOUT_MS = 10_000L

/**
 * The followed device stopped (the server's active device became null) and has nothing to show:
 * keep following it this long, so a blank push between two tracks doesn't flip the player, then
 * drop back to local (one-player.md acceptance 3: "within about 5 s").
 */
const val FOLLOW_GRACE_MS = 4_000L

data class ConnectState(
    /** A MĒDU Server: follow the account's active device. Plain Jellyfin: only a device the user picks. */
    val auto: Boolean = false,
    /** The account's devices, as last pushed or polled; null until the first list. */
    val list: DeviceList? = null,
    /** The feed sequence number of [list]; older lists are dropped. */
    val seq: Long = 0,
    /** When [list] arrived (elapsed ms): the reported positions were true then. */
    val listAtMs: Long = 0,
    /** The active device: the server's, or worked out here for servers that don't say ([activeOf]). */
    val activeId: String? = null,
    val mode: Mode = Mode.Local,
    val transfer: PendingTransfer? = null,
    /** This phone's own player is playing (from the service, whatever the session shows). */
    val localPlaying: Boolean = false,
    /** When each device was first seen playing (epoch s), for [deriveActive] on old servers. */
    val playingSince: Map<String, Double> = emptyMap(),
    /** When the followed device lost the active role with nothing to show (elapsed ms), for [FOLLOW_GRACE_MS]. */
    val idleSinceMs: Long? = null,
) {
    val followingId: String? get() = (mode as? Mode.Following)?.deviceId
    val following: Device? get() = list?.byId(followingId)
}

sealed interface ConnectEvent {
    /** A new session (or signed out, offline mode): start from nothing. */
    data class Reset(val auto: Boolean) : ConnectEvent

    /** A device list from the socket or a poll, stamped with its feed [seq]. */
    data class DevicesReceived(val list: DeviceList, val seq: Long, val nowMs: Long, val nowSec: Double) : ConnectEvent

    data class LocalPlayingChanged(val playing: Boolean, val nowMs: Long) : ConnectEvent

    /** The user picked another device in the picker: the music moves there (or it is just controlled). */
    data class PickDevice(val deviceId: String, val nowMs: Long) : ConnectEvent

    /** "This phone · Play here". */
    data class PlayHere(val nowMs: Long) : ConnectEvent

    /** The transfer call for the pending move failed. */
    data class TransferFailed(val nowMs: Long) : ConnectEvent

    /** Time passed (a transfer deadline or the follow grace). */
    data class Tick(val nowMs: Long) : ConnectEvent

    /** The user stopped playback: drop any pending move, quietly. */
    data class Stop(val nowMs: Long) : ConnectEvent
}

/** Something to tell the user. */
sealed interface ConnectNotice {
    data class Disconnected(val name: String) : ConnectNotice
    data class TransferFailed(val to: String) : ConnectNotice
    /** [to] didn't become active in time; [stillOn] is what the server still shows. */
    data class TransferTimedOut(val to: String, val stillOn: String?) : ConnectNotice

    val text: String
        get() = when (this) {
            is Disconnected -> "$name disconnected"
            is TransferFailed -> "Couldn't move the music to $to"
            is TransferTimedOut -> "$to didn't take over" + (stillOn?.let { " — still playing on $it" } ?: "")
        }
}

/** Why a pending transfer ended (for the log and the tests). */
enum class TransferEnd { Done, Failed, TimedOut, Superseded, Gone, Settled, Cancelled }

/** One reduction: the new state, what to tell the user, and why (for the log). */
data class Step(
    val state: ConnectState,
    val notices: List<ConnectNotice> = emptyList(),
    val ended: TransferEnd? = null,
    val reason: String = "",
)

private fun DeviceList?.find(id: String?): Device? = this?.byId(id)

/** Can be followed: another device, online, that takes commands. */
fun usable(d: Device?): Boolean = d != null && !d.current && d.online && d.controllable

fun reduce(s: ConnectState, e: ConnectEvent): Step = when (e) {
    is ConnectEvent.Reset -> Step(ConnectState(auto = e.auto), reason = "reset")

    is ConnectEvent.DevicesReceived -> {
        if (e.seq <= s.seq && s.list != null) Step(s, reason = "stale list #${e.seq} (have #${s.seq})")
        else {
            val since = notePlayingSince(s.playingSince, e.list.devices, e.nowSec)
            val active = activeOf(e.list, e.nowSec, since)
            decide(s, s.copy(list = e.list, seq = e.seq, listAtMs = e.nowMs, activeId = active, playingSince = since), e.nowMs, "list #${e.seq}")
        }
    }

    is ConnectEvent.LocalPlayingChanged ->
        if (e.playing == s.localPlaying) Step(s)
        else decide(s, s.copy(localPlaying = e.playing), e.nowMs, if (e.playing) "playing here" else "paused here")

    is ConnectEvent.PickDevice -> {
        val target = s.list.find(e.deviceId)
        when {
            target == null || target.current -> reduce(s, ConnectEvent.PlayHere(e.nowMs))
            // Plain Jellyfin has no active device to confirm a move: the pick is the followed device.
            !s.auto -> decide(s, s.copy(mode = Mode.Following(e.deviceId, picked = true), transfer = null), e.nowMs, "picked ${target.name}")
            else -> decide(s, s.copy(transfer = PendingTransfer(e.deviceId, s.activeId, e.nowMs)), e.nowMs, "picked ${target.name}")
        }
    }

    is ConnectEvent.PlayHere ->
        if (!s.auto) decide(s, s.copy(mode = Mode.Local, transfer = null), e.nowMs, "play here")
        else decide(s, s.copy(transfer = PendingTransfer(null, s.activeId, e.nowMs)), e.nowMs, "play here")

    is ConnectEvent.TransferFailed -> {
        val t = s.transfer
        if (t == null) Step(s)
        else {
            val to = t.to?.let { s.list.find(it)?.name ?: it } ?: "this phone"
            val step = decide(s, s.copy(transfer = null), e.nowMs, "transfer failed")
            step.copy(notices = listOf<ConnectNotice>(ConnectNotice.TransferFailed(to)) + step.notices, ended = TransferEnd.Failed)
        }
    }

    is ConnectEvent.Tick -> decide(s, s, e.nowMs, "tick")

    // Drops a pending move; what to follow is then worked out again (the active device still wins).
    is ConnectEvent.Stop -> {
        val step = decide(s, s.copy(transfer = null, idleSinceMs = null), e.nowMs, "stopped", quiet = true)
        if (s.transfer != null) step.copy(ended = TransferEnd.Cancelled) else step
    }
}

/**
 * Work out the mode for [next] (which already holds the new inputs); [prev] is the state before,
 * for the "X disconnected" notice. [quiet]: no notice (the user stopped).
 */
private fun decide(prev: ConnectState, next: ConnectState, nowMs: Long, trigger: String, quiet: Boolean = false): Step {
    val (state, ended, reason) = resolve(next, nowMs)
    val notices = ArrayList<ConnectNotice>()
    val t = next.transfer
    if (t != null && ended == TransferEnd.TimedOut) {
        val to = t.to?.let { next.list.find(it)?.name ?: it } ?: "this phone"
        notices += ConnectNotice.TransferTimedOut(to, next.list.find(state.activeId)?.name)
    }
    // Dropped a device that went away (not on the user's stop, nor with a transfer error already said): say so, once.
    val was = prev.followingId
    if (!quiet && notices.isEmpty() && was != null && state.followingId != was) {
        val now = state.list.find(was)
        if (now == null || !now.online) notices += ConnectNotice.Disconnected(prev.list.find(was)?.name ?: now?.name ?: was)
    }
    return Step(state, notices, ended, "$reason [$trigger]")
}

private data class Resolved(val state: ConnectState, val ended: TransferEnd?, val reason: String)

private fun resolve(s: ConnectState, now: Long): Resolved {
    val list = s.list
    var ended: TransferEnd? = null
    val t = s.transfer
    if (t != null && s.auto) {
        val target = list.find(t.to)
        val me = list?.me
        val hereNow = s.localPlaying || (me != null && s.activeId == me.id)
        val elsewhere = s.activeId != null && s.activeId != t.from && s.activeId != t.to && !(t.to == null && hereNow)
        when {
            t.to != null && !usable(target) -> ended = TransferEnd.Gone
            t.to != null && s.activeId == t.to ->
                return Resolved(s.copy(mode = Mode.Following(t.to), transfer = null, idleSinceMs = null), TransferEnd.Done, "moved to ${target!!.name}")
            t.to == null && hereNow ->
                return Resolved(s.copy(mode = Mode.Local, transfer = null, idleSinceMs = null), TransferEnd.Done, "moved here")
            elsewhere -> ended = TransferEnd.Superseded
            now - t.sinceMs >= TRANSFER_TIMEOUT_MS -> ended = if (s.activeId == null) TransferEnd.Settled else TransferEnd.TimedOut
            else -> {
                val mode = if (t.to != null) Mode.Following(t.to, picked = true) else Mode.Local
                return Resolved(s.copy(mode = mode, idleSinceMs = null), null, "moving to ${target?.name ?: "this phone"}")
            }
        }
    }
    // A settled pick (nothing active to confirm it) stays as the followed device.
    val base = when {
        t == null -> s
        ended == TransferEnd.Settled && t.to != null -> s.copy(transfer = null, mode = Mode.Following(t.to, picked = true))
        else -> s.copy(transfer = null)
    }
    val (mode, idle, reason) = rule(base, now)
    return Resolved(base.copy(mode = mode, idleSinceMs = idle), ended, reason)
}

/** The desktop's follow_target, with [FOLLOW_GRACE_MS] for a followed device that went idle. */
private fun rule(s: ConnectState, now: Long): Triple<Mode, Long?, String> {
    val list = s.list ?: return Triple(s.mode, null, "no list yet")
    val current = s.mode as? Mode.Following
    val followed = list.byId(current?.deviceId)
    if (!s.auto) {
        return if (current != null && usable(followed)) Triple(current, null, "picked ${followed!!.name}")
        else Triple(Mode.Local, null, "plain Jellyfin")
    }
    if (s.localPlaying) return Triple(Mode.Local, null, "playing here")
    val active = list.byId(s.activeId)
    return when {
        s.activeId == null -> when {
            current == null || !usable(followed) -> Triple(Mode.Local, null, "no active device")
            current.picked || followed!!.playing != null -> Triple(current, null, "no active device, still ${followed!!.name}")
            s.idleSinceMs == null || now - s.idleSinceMs < FOLLOW_GRACE_MS ->
                Triple(current, s.idleSinceMs ?: now, "${followed.name} idle, holding")
            else -> Triple(Mode.Local, null, "${followed.name} stopped")
        }
        active?.current == true || s.activeId == list.me?.id -> Triple(Mode.Local, null, "active is this phone")
        usable(active) -> Triple(Mode.Following(active!!.id), null, "active is ${active.name}")
        else -> Triple(Mode.Local, null, "active ${active?.name ?: s.activeId} not controllable or offline")
    }
}

/** When the reducer next needs a [ConnectEvent.Tick] (elapsed ms), or null. */
fun nextDeadline(s: ConnectState): Long? = listOfNotNull(
    s.transfer?.takeIf { s.auto }?.let { it.sinceMs + TRANSFER_TIMEOUT_MS },
    s.idleSinceMs?.let { it + FOLLOW_GRACE_MS },
).minOrNull()
