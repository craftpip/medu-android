package pe.boniface.medu.connect

import pe.boniface.medu.data.Device
import pe.boniface.medu.data.DeviceList

/*
 * Servers from before "one player per account" (the live one, for now) don't send
 * `active_device_id`: the app works the active device out from the list by the server's rule.
 */

/** A paused device stays the active one for this long after it last played. */
const val ACTIVE_PAUSED_SECONDS = 30 * 60

/**
 * The server's rule for the active device, for servers that don't send `active_device_id` yet:
 * the online device that is playing (the one that started most recently, by [playingSince]
 * epoch seconds, else the latest seen); otherwise the online device paused on something that
 * played most recently, within [ACTIVE_PAUSED_SECONDS]; otherwise null.
 */
fun deriveActive(devices: List<Device>, nowSec: Double, playingSince: Map<String, Double> = emptyMap()): String? {
    val online = devices.filter { it.online && it.playing != null }
    val playing = online.filter { it.playing?.paused == false }
    if (playing.isNotEmpty()) {
        return playing.maxWith(compareBy<Device>({ playingSince[it.id] ?: 0.0 }, { it.lastSeen ?: 0.0 })).id
    }
    return online.filter { (it.lastSeen ?: 0.0) >= nowSec - ACTIVE_PAUSED_SECONDS }.maxByOrNull { it.lastSeen ?: 0.0 }?.id
}

/**
 * When each playing device was first seen playing (epoch seconds), carried from one device list
 * to the next; devices that stopped playing drop out.
 */
fun notePlayingSince(previous: Map<String, Double>, devices: List<Device>, nowSec: Double): Map<String, Double> =
    devices.filter { it.online && it.playing?.paused == false }.associate { it.id to (previous[it.id] ?: nowSec) }

/** The active device's id: the server's when it says, otherwise [deriveActive]. */
fun activeOf(list: DeviceList, nowSec: Double, playingSince: Map<String, Double>): String? =
    if (list.reported) list.activeId else deriveActive(list.devices, nowSec, playingSince)
