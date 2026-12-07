package pe.boniface.medu.connect

import pe.boniface.medu.data.DeviceList
import pe.boniface.medu.data.LastState

/*
 * The account's last player state while no device is active (G2/G3 in medu docs/USER-REQUESTS.md):
 * like Spotify, every app keeps showing what played last (track, cover, position, paused) and its
 * play button continues that here, rather than this phone's own older queue.
 */

/**
 * The account's last state in [list]: the server's `last_state`, or on servers that don't send
 * it, the most recently updated device's paused or remembered (`resume`) song.
 */
fun accountLastState(list: DeviceList?): LastState? {
    if (list == null) return null
    if (list.lastStateReported) return list.lastState
    val best = list.devices.mapNotNull { d ->
        val p = d.playing ?: d.resume ?: return@mapNotNull null
        Triple(d, p, p.updated ?: d.lastSeen ?: 0.0)
    }.maxByOrNull { it.third } ?: return null
    val (d, p, at) = best
    return LastState(
        deviceId = d.id, deviceName = d.name, track = p.track, positionMs = p.positionMs,
        paused = p.paused, queueLength = p.queueLength, shuffle = d.shuffle == true,
        repeatMode = d.repeatMode ?: 0, updated = at.takeIf { it > 0 }, fm = p.fm,
    )
}

/**
 * What the player shows when this phone follows no one: the account's last state, or null for
 * this phone's own player. Null while following, on plain Jellyfin, while this phone plays, while
 * a device is active (that one is followed, or it is this phone), and when the last state is this
 * phone's own and its queue is still here ([ownQueue]). Kept while a "Play here" for it is on its
 * way, so the player doesn't flash the old local queue before the music arrives.
 */
fun shownLastState(s: ConnectState, ownQueue: Boolean): LastState? {
    if (!s.auto || s.mode != Mode.Local || s.localPlaying) return null
    val list = s.list ?: return null
    val t = s.transfer
    if (t != null && t.to != null) return null
    if (s.activeId != null && t == null) {
        val active = list.byId(s.activeId)
        // A device is playing or paused on something: it is followed (or it is this phone).
        if (active == null || active.current || usable(active)) return null
    }
    val last = accountLastState(list) ?: return null
    if (last.deviceId == list.me?.id && ownQueue) return null
    return last
}
