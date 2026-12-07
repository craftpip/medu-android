package pe.boniface.medu.player

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.abs
import pe.boniface.medu.app.AppContainer
import pe.boniface.medu.data.Fade
import pe.boniface.medu.data.crossLevels
import pe.boniface.medu.data.crossfadeAt

/**
 * Crossfade, on top of a player that has none. The [main] player stays the one truth (the queue,
 * the session, the notification, the reports): at the crossing it moves on to the next item, which
 * comes in from its start, while [helper], got ready a few seconds before on the same item, plays
 * the tail of the one it left, fading out, and is then stopped.
 *
 * Ordinary playback crosses by the listener's setting, only where a track plays to its natural end
 * and another follows. A station crosses where its server says (see [Fm.crossHere]), never by the
 * setting. Anything else (a skip, a seek, the queue changing, playback leaving this phone) ends a
 * crossing at once; when the helper isn't ready in time there is simply none.
 *
 * [levelOf] is an item's own level (its normalization gain); [outer] what the station's levels and
 * the like multiply both sides by; [onLevel] is told when [incoming] changes. Main thread only.
 */
class Crossfader(
    private val main: Player,
    private val helper: Player,
    private val app: AppContainer,
    private val scope: CoroutineScope,
    private val levelOf: (MediaItem?) -> Float,
    private val outer: () -> Float,
    private val onLevel: () -> Unit,
) {
    /** Where the current item gives way to the next: [next] in the queue, at [at] ms into it, as [fade] says. */
    private data class Plan(val index: Int, val id: String, val next: Int, val at: Long, val fade: Fade, val station: Boolean)

    /** A crossing under way: the tail of [item] (from [at] ms) on the helper, [next] on the main player. */
    private class Crossing(val item: MediaItem?, val at: Long, val fade: Fade, val next: Int)

    /** How loud the main player's item is let be (0 to 1) as it comes in over the one before; the player multiplies its volume by this. */
    var incoming = 1f
        private set

    private var plan: Plan? = null
    /** The helper holds the plan's item, from just before its crossing. */
    private var ready = false
    private var crossing: Crossing? = null
    private var watch: Job? = null
    private var timer: Job? = null
    private var fading: Job? = null
    /** This class's own move to the next item, which is not the listener skipping. */
    private var moving = false

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(Player.EVENT_PLAY_WHEN_READY_CHANGED, Player.EVENT_PLAYBACK_SUPPRESSION_REASON_CHANGED)) follow()
            if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED)) watchWhilePlaying()
            if (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) && main.playbackState == Player.STATE_IDLE) cancel("the player stopped")
        }

        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
            if (moving) return
            // A seek or a skip by the listener (or a station keeping to its clock): nothing crosses on it.
            if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT ||
                reason == Player.DISCONTINUITY_REASON_REMOVE || reason == Player.DISCONTINUITY_REASON_SKIP
            ) cancel("moved by hand")
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (!moving) cancel(null)
        }
    }

    init {
        main.addListener(listener)
    }

    fun release() {
        main.removeListener(listener)
        cancel(null)
        watch?.cancel()
    }

    /** Playing here: look every moment for a crossing coming up. Not playing: nothing to look for. */
    private fun watchWhilePlaying() {
        if (main.playWhenReady && watch?.isActive != true) {
            watch = scope.launch {
                while (isActive && main.playWhenReady) {
                    look()
                    delay(LOOK_MS)
                }
            }
        }
    }

    /** What crosses next, by the station or by the setting; null for nothing. */
    private fun planNow(): Plan? {
        // Controlling another device: this phone plays nothing of it.
        if (app.connect.target.value != null) return null
        val i = main.currentMediaItemIndex
        val id = main.currentMediaItem?.mediaId ?: return null
        if (app.fm.isLive) {
            val (next, at, fade) = app.fm.crossHere(main) ?: return null
            return Plan(i, id, next, at, fade, station = true)
        }
        val setting = app.store.settings.value.crossfade
        val at = crossfadeAt(setting, main.duration, main.hasNextMediaItem(), main.repeatMode == Player.REPEAT_MODE_ONE) ?: return null
        return Plan(i, id, main.nextMediaItemIndex, at, Fade(setting.toDouble()), station = false)
    }

    private fun look() {
        if (crossing != null) return
        val now = planNow()
        val old = plan
        // The same crossing, its moment refined (a length learnt better): the one armed stands.
        val same = old != null && now != null && now.copy(at = old.at) == old && abs(now.at - old.at) < SAME_MS
        if (!same && now != old) {
            disarm()
            plan = now
        }
        val p = plan ?: return
        val position = main.currentPosition
        // Already past where the helper would start (a seek landed there): this one ends as it is.
        if (!ready && position > p.at - PRE_ROLL_MS - LOOK_MS) return
        if (!ready && p.at - position <= PREPARE_MS) {
            helper.setMediaItem(main.currentMediaItem ?: return, (p.at - PRE_ROLL_MS).coerceAtLeast(0))
            helper.volume = 0f
            helper.playWhenReady = false
            helper.prepare()
            ready = true
            log("ready to cross at ${p.at} ms into ${p.id}")
        }
        if (ready && timer == null && p.at - position <= PRE_ROLL_MS + 2 * LOOK_MS) {
            val armed = p
            timer = scope.launch {
                // Just before the crossing the helper starts, silent, so its sound is flowing by then.
                until(armed.at - PRE_ROLL_MS)
                if (plan !== armed) return@launch
                if (helper.playbackState != Player.STATE_READY) return@launch late(armed)
                helper.play()
                until(armed.at)
                if (plan !== armed || main.currentMediaItemIndex != armed.index || main.currentPosition < armed.at) return@launch
                cross(armed)
            }
        }
    }

    /** Wait until the main player is [at] ms into its item (short of it only when it stops playing). */
    private suspend fun until(at: Long) {
        while (main.playWhenReady) {
            val left = at - main.currentPosition
            if (left <= 0 || plan == null) return
            delay(if (left > 60) left - 40 else 5)
        }
    }

    /** The helper wasn't ready in time: no crossing. A station still moves on at its slot's end. */
    private suspend fun late(p: Plan) {
        log("the helper wasn't ready: no crossfade")
        // Let go of the helper, but not of this wait (it runs in the timer, which disarming would stop).
        helper.stop()
        helper.clearMediaItems()
        ready = false
        if (!p.station) return
        until(p.at)
        if (plan !== p || main.currentMediaItemIndex != p.index || main.currentPosition < p.at) return
        move(p.next)
    }

    private fun cross(p: Plan) {
        // What follows now (the queue may have changed since the plan was made); nothing: no crossing.
        val next = if (p.station) p.next else main.nextMediaItemIndex
        if (next == androidx.media3.common.C.INDEX_UNSET || next >= main.mediaItemCount) return cancel("nothing follows")
        val c = Crossing(main.currentMediaItem, p.at, p.fade, next)
        crossing = c
        log("crossing to $next over ${p.fade}")
        // Both levels set before the move: the tail takes over from the main player as it moves on.
        levels(c)
        move(next)
        fading = scope.launch {
            while (isActive && crossing === c) {
                delay(STEP_MS)
                levels(c)
            }
        }
    }

    private fun move(next: Int) {
        moving = true
        try {
            if (app.fm.isLive) app.fm.handedOver()
            main.seekTo(next, 0L)
        } finally {
            moving = false
        }
        plan = null
        timer = null
    }

    /** Set both sides' levels for where the crossing has got to; over, the helper stops. */
    private fun levels(c: Crossing) {
        // Each side by its own player's position, so a pause holds the fade where it is.
        val out = ((helper.currentPosition - c.at) / 1000.0).coerceAtLeast(0.0)
        val into = if (crossing === c && main.currentMediaItemIndex == c.next) main.currentPosition / 1000.0 else 0.0
        val (outLevel, _) = crossLevels(out, c.fade)
        val (_, inLevel) = crossLevels(into, c.fade)
        val tailDone = out >= c.fade.seconds || helper.playbackState == Player.STATE_ENDED
        if (tailDone) {
            if (helper.mediaItemCount > 0) {
                helper.stop()
                helper.clearMediaItems()
            }
        } else helper.volume = levelOf(c.item) * outer() * outLevel
        setIncoming(inLevel)
        if (tailDone && into >= c.fade.seconds) finish()
    }

    private fun finish() {
        crossing = null
        fading?.cancel()
        fading = null
        ready = false
        setIncoming(1f)
    }

    /** Pausing the main player pauses the tail with it; resuming resumes both. */
    private fun follow() {
        if (crossing == null && !ready) return
        val on = main.playWhenReady && main.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
        if (crossing != null) helper.playWhenReady = on
        // Paused in the run-up, just before a crossing: this one ends as it is.
        else if (!on) cancel("paused")
    }

    /** Nothing crosses now: the helper let go, the main player at its full level. */
    private fun cancel(why: String?) {
        if (why != null && (crossing != null || ready)) log("no crossfade: $why")
        disarm()
        if (crossing != null) finish()
    }

    private fun disarm() {
        timer?.cancel()
        timer = null
        plan = null
        if (ready || crossing != null) {
            helper.stop()
            helper.clearMediaItems()
        }
        ready = false
        crossing = null
        fading?.cancel()
        fading = null
        setIncoming(1f)
    }

    private fun setIncoming(v: Float) {
        if (v == incoming) return
        incoming = v
        onLevel()
    }

    private fun log(text: String) {
        if (pe.boniface.medu.BuildConfig.DEBUG) android.util.Log.d("MEDU-XFADE", text)
    }

    private companion object {
        /** How often a crossing coming up is looked for (ms). */
        const val LOOK_MS = 200L
        /** The helper is given the item this long (ms) before the crossing. */
        const val PREPARE_MS = 6_000L
        /** It starts, silent, this long (ms) before the crossing, so its sound is flowing when it takes over. */
        const val PRE_ROLL_MS = 300L
        /** A crossing's moment moving less than this (ms) is the same crossing. */
        const val SAME_MS = 1_000L
        /** The levels are set this often (ms) while crossing. */
        const val STEP_MS = 30L
    }
}
