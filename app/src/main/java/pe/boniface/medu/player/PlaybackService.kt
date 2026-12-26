package pe.boniface.medu.player

import android.app.PendingIntent
import android.content.Intent
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import pe.boniface.medu.MeduApp
import pe.boniface.medu.data.PlayState
import pe.boniface.medu.data.SavedQueue
import pe.boniface.medu.data.volumePercent
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import pe.boniface.medu.data.Track
import pe.boniface.medu.ui.MainActivity
import kotlin.math.pow

/**
 * Owns the ExoPlayer and the MediaSession: background playback, the media notification,
 * lock screen and headset buttons. The UI talks to it through [PlayerConnection].
 */
@UnstableApi
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val app get() = (application as MeduApp).container
    private var remote: RemoteLink? = null
    private var echo: EchoReceiver? = null
    private lateinit var exo: ExoPlayer
    private var reporter: Reporter? = null
    private var volumeWatch: android.database.ContentObserver? = null
    private var volumeReceiver: android.content.BroadcastReceiver? = null
    /**
     * The library the player's queue belongs to (null = All Libraries). Saves go under it, never
     * under a selection that changed since, and a switch saves it here before loading the new one.
     */
    private var queueLibrary: String? = null
    private var static: StaticPlayer? = null
    private var overPlayer: ExoPlayer? = null
    private var tailPlayer: ExoPlayer? = null
    private var crossfader: Crossfader? = null

    override fun onCreate() {
        super.onCreate()
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent("MEDU-Android")
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(30_000)
            .setAllowCrossProtocolRedirects(true)
        val authed = ResolvingDataSource.Factory(DefaultDataSource.Factory(this, http)) { spec ->
            val auth = app.backend.value?.authFor(spec.uri.toString())
            if (auth != null) spec.withAdditionalHeaders(mapOf("Authorization" to auth)) else spec
        }
        // Played audio stays on disk, so replays and seeking back cost no data.
        val streamed = CacheDataSource.Factory()
            .setCache(cache(this))
            .setUpstreamDataSourceFactory(authed)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        // Downloaded files play straight from storage, without a copy in the stream cache.
        val cached = DataSource.Factory { LocalOrStreamed(FileDataSource(), streamed.createDataSource()) }
        // A deep buffer rides out slow or patchy connections.
        val load = DefaultLoadControl.Builder()
            .setBufferDurationsMs(30_000, 180_000, 1_500, 3_000)
            .build()
        // A plain constant-bitrate MP3 has no index: without these ExoPlayer can't seek in it, and
        // tuning in to a station hours into one long file would read everything before that point.
        val extractors = androidx.media3.extractor.DefaultExtractorsFactory()
            .setConstantBitrateSeekingEnabled(true)
            .setConstantBitrateSeekingAlwaysEnabled(true)
        // The main player's sound also passes a tap that Orbits reads while it is on screen.
        val renderers = object : androidx.media3.exoplayer.DefaultRenderersFactory(this) {
            override fun buildAudioSink(context: android.content.Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean) =
                TapSink(
                    androidx.media3.exoplayer.audio.DefaultAudioSink.Builder(context)
                        .setEnableFloatOutput(enableFloatOutput)
                        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                        .setAudioProcessors(arrayOf(TapProcessor()))
                        .build()
                )
        }
        val player = ExoPlayer.Builder(this, renderers)
            .setMediaSourceFactory(DefaultMediaSourceFactory(cached, extractors))
            .setLoadControl(load)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
        exo = player
        app.localPlayer = player
        app.preferredOutput.value?.let(player::setPreferredAudioDevice)
        reporter = Reporter(player).also(player::addListener)
        player.addListener(app.places.watch(player))
        // MĒDU FM: the station's clock, the dial and the static between stations.
        val noise = StaticPlayer(log = pe.boniface.medu.BuildConfig.DEBUG)
        static = noise
        // What the studio plays over a station: a player of its own, heard only while the station
        // plays (which holds the audio focus), so none of its own, no session and no reports.
        val over = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(cached, extractors))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                /* handleAudioFocus = */ false,
            )
            .build()
        overPlayer = over
        app.fm.attach(player, noise, over)
        // Crossfade: the tail of the item left behind plays on here, fading out, as the next comes in.
        // Same terms as the over player: heard only alongside the main one.
        val tail = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(cached, extractors))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                /* handleAudioFocus = */ false,
            )
            .build()
        tailPlayer = tail
        crossfader = Crossfader(
            player, tail, app, main,
            levelOf = { item -> normalLevel(item?.let(PlayerConnection::trackOf)) },
            outer = { app.fm.music.value * app.fm.duck.value * app.output.gain.value },
            onLevel = { reporter?.applyGain() },
        )
        main.launch { app.preferredOutput.collect { noise.setDevice(it); over.setPreferredAudioDevice(it); tail.setPreferredAudioDevice(it) } }
        main.launch { app.fm.music.collect { reporter?.applyGain() } }
        // The picked output's own volume (see OutputVolume): every sound here follows it at once.
        main.launch {
            app.output.gain.collect { g ->
                reporter?.applyGain()
                app.fm.outputGainChanged()
                noise.setGain(g)
            }
        }
        main.launch { app.fm.duck.collect { reporter?.applyGain() } }
        player.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady) pausedLocally()
            }

            // Playing here means meant to play here: a song buffering, or the gap while the
            // next station comes in, is still this phone playing, so it never starts following
            // whichever device the server calls active in that moment.
            override fun onEvents(player: Player, events: Player.Events) {
                val meant = player.playWhenReady && player.mediaItemCount > 0 &&
                    (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)
                app.player.setLocalPlaying(meant)
            }
        })
        // MĒDU Party: other devices can see and control this phone while the service runs.
        val link = RemoteLink(this, app, player, main) { reporter?.requestReport() }
        remote = link
        app.remoteLink = link
        main.launch {
            // Jellyfin's /socket doesn't depend on the MĒDU endpoints, so learning that the server is a
            // MĒDU Server (a new session) doesn't reconnect it; a new account, library or name does.
            val sameLink = { x: pe.boniface.medu.data.MusicBackend?, y: pe.boniface.medu.data.MusicBackend? ->
                x?.session?.withMedu(false) == y?.session?.withMedu(false)
            }
            combine(app.backend.distinctUntilChanged(sameLink), app.store.settings) { b, s -> (if (s.offline) null else b) to s.allowRemote }
                .distinctUntilChanged()
                .collect { (b, allow) -> link.update(b, allow) }
        }
        // MĒDU Echo: live audio from the user's computers, mixed over the music.
        val echoes = EchoReceiver(this, app, main, ::showEchoAsk)
        echo = echoes
        main.launch {
            combine(app.backend, app.medu, app.store.settings) { b, medu, s -> if (medu && !s.offline) b else null }
                .distinctUntilChanged()
                .collect { echoes.update(it) }
        }
        // Echo starting or stopping, the app shown or left: keep the phone reachable (or let it go).
        main.launch {
            combine(EchoHub.live.map { it.isNotEmpty() }.distinctUntilChanged(), app.uiSeenAt) { _, _ -> }
                .collect { recheckReachable() }
        }
        // The media notification gets "Leave live audio" while a stream plays.
        main.launch {
            EchoHub.live.map { it.isNotEmpty() }.distinctUntilChanged().collect { on ->
                session?.setCustomLayout(
                    if (on) com.google.common.collect.ImmutableList.of(
                        androidx.media3.session.CommandButton.Builder()
                            .setDisplayName("Leave live audio")
                            .setIconResId(android.R.drawable.ic_menu_close_clear_cancel)
                            .setSessionCommand(androidx.media3.session.SessionCommand(ECHO_LEAVE, android.os.Bundle.EMPTY))
                            .build()
                    ) else com.google.common.collect.ImmutableList.of()
                )
            }
        }
        // Volume changes (hardware keys, other apps) go out with the next report.
        volumeWatch = object : android.database.ContentObserver(android.os.Handler(mainLooper)) {
            override fun onChange(selfChange: Boolean) { reporter?.requestReport() }
        }.also { contentResolver.registerContentObserver(android.provider.Settings.System.CONTENT_URI, true, it) }
        // Settings.System is written up to a second late (and not on every device): the broadcast is immediate.
        volumeReceiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: android.content.Context, intent: Intent) {
                val stream = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1)
                if (stream == -1 || stream == android.media.AudioManager.STREAM_MUSIC) reporter?.requestReport()
            }
        }.also {
            val filter = android.content.IntentFilter().apply {
                addAction("android.media.VOLUME_CHANGED_ACTION")
                addAction("android.media.STREAM_MUTE_CHANGED_ACTION")
            }
            androidx.core.content.ContextCompat.registerReceiver(this, it, filter, androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
        }

        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val fmPlayer = SessionPlayer(player, app)
        // Going live or off changes which buttons work (Next scans, the seek bar is gone), and a
        // live station has no length and its name under the song (see SessionPlayer).
        main.launch {
            // Tuning in and coming through too: the bar shows from the moment the station is heard.
            app.fm.ui.map { Triple(it.live, it.name, it.tuning || it.loading) }.distinctUntilChanged().collect {
                fmPlayer.liveChanged()
                fmPlayer.commandsChanged()
            }
        }
        // The status bar icon says what plays: a Radio station, a Mix, or anything else.
        setMediaNotificationProvider(notifications)
        main.launch {
            combine(app.fm.ui.map { it.live }, app.player.state) { _, _ -> smallIcon() }
                .distinctUntilChanged()
                .collect { icon ->
                    if (notifications.icon == icon) return@collect
                    notifications.icon = icon
                    refreshNotification()
                }
        }
        // Playing through an output that isn't Android's media output: the session's volume is
        // that output's own, so the volume keys (on the lock screen too) and the system slider
        // turn it, not the output Android would have used.
        main.launch { app.output.offRoute.collect { fmPlayer.commandsChanged(); fmPlayer.deviceChanged() } }
        main.launch { app.output.level.collect { fmPlayer.deviceChanged() } }
        session = MediaSession.Builder(this, fmPlayer)
            .setSessionActivity(open)
            // Wide covers (e.g. video thumbnails) show as their centre square everywhere.
            .setBitmapLoader(CacheBitmapLoader(SquareBitmapLoader(DataSourceBitmapLoader(this))))
            .setCallback(object : MediaSession.Callback {
                override fun onConnect(mediaSession: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
                    val commands = MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                        .add(androidx.media3.session.SessionCommand(ECHO_LEAVE, android.os.Bundle.EMPTY)).build()
                    // Android's own media controls (the shade, the lock screen) can drag a song's
                    // bar, so it has its dot; a live station has no seeking (SessionPlayer), so none.
                    val player = MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(mediaSession)
                        .setAvailableSessionCommands(commands).setAvailablePlayerCommands(player).build()
                }

                override fun onCustomCommand(
                    session: MediaSession, controller: MediaSession.ControllerInfo,
                    customCommand: androidx.media3.session.SessionCommand, args: android.os.Bundle,
                ): ListenableFuture<androidx.media3.session.SessionResult> {
                    if (customCommand.customAction == ECHO_LEAVE) EchoHub.leaveAll()
                    return Futures.immediateFuture(androidx.media3.session.SessionResult(androidx.media3.session.SessionResult.RESULT_SUCCESS))
                }

                // Controllers may drop MediaItem.localConfiguration; the URI also travels in requestMetadata.
                override fun onAddMediaItems(
                    mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>,
                ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(
                    mediaItems.map { item ->
                        if (item.localConfiguration != null) item
                        else item.buildUpon().setUri(item.requestMetadata.mediaUri).build()
                    }.toMutableList()
                )
            })
            .build()
        queueLibrary = app.store.settings.value.libraryId
        restore(player)
        // Each library keeps its own queue: switching saves this one (where it was) and puts the
        // new library's back, paused. Switching back brings this one back as it was.
        main.launch {
            app.store.settings.map { it.libraryId }.distinctUntilChanged().collect { lib ->
                if (lib == queueLibrary) return@collect
                saving?.cancel()
                save(player)
                app.fm.stop()
                app.player.stopRadio()
                // Stopped, and reported so (the transition to nothing reports the track stopped).
                player.pause()
                player.stop()
                player.clearMediaItems()
                queueLibrary = lib
                restore(player)
            }
        }
        // While this phone controls another device, the notification and volume keys drive that device.
        val stand = RemoteDevicePlayer(app.player)
        main.launch { app.player.state.collect { stand.refresh() } }
        // Follows ConnectManager's mode. Commands are routed by ConnectManager's state, not by which
        // player the session holds, so the swap only moves the notification and system controls.
        main.launch {
            // Also while the account's last state is shown (nothing plays anywhere): the notification
            // shows it and its Play continues it here, not this phone's stale local queue.
            combine(app.connect.target, app.connect.idle) { t, i -> t != null || i != null }.distinctUntilChanged().collect { remote ->
                // FM plays on this phone only: the music moving to another device leaves the station.
                if (remote && app.connect.target.value != null) app.fm.stop()
                val want = if (remote) stand else fmPlayer
                if (session?.player !== want) session?.player = want
            }
        }
    }

    /** Put the last queue back, paused, so Play continues where the user left off. */
    private fun restore(player: ExoPlayer) {
        val saved = app.store.queue(queueLibrary)
        if (app.backend.value == null) return
        if (saved.tracks.isEmpty() || player.mediaItemCount > 0) return
        // Still on the station that was live: its songs come back as the station's, never as ordinary songs.
        if (saved.fm != null && app.fm.restore(player, saved.fm, saved.tracks, saved.index)) return
        app.player.setSource(saved.source)
        val current = saved.tracks.getOrNull(saved.index)
        val pairs = saved.tracks.mapNotNull { t -> PlayerConnection.playable(app, t)?.let { t to it } }
        if (pairs.isEmpty()) return
        val index = pairs.indexOfFirst { it.first === current }
        player.setMediaItems(pairs.map { it.second }, index.coerceAtLeast(0), if (index >= 0) saved.positionMs else 0L)
        player.prepare()
        // The radio that was filling it carries on when it plays.
        app.player.resumeRadio(saved.radio)
    }

    /** Listen / Ignore from the "Ask first" notification. */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val stream = intent?.getStringExtra(EXTRA_STREAM)
        when (intent?.action) {
            ACTION_ECHO_LISTEN -> { stream?.let(EchoHub::listen); return START_NOT_STICKY }
            ACTION_ECHO_IGNORE -> { stream?.let(EchoHub::ignore); return START_NOT_STICKY }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    private fun showEchoAsk(ask: EchoAsk?) {
        val nm = getSystemService(android.app.NotificationManager::class.java)
        if (ask == null) return nm.cancel(ECHO_NOTIFICATION)
        nm.createNotificationChannel(
            android.app.NotificationChannel(ECHO_CHANNEL, "MĒDU Echo", android.app.NotificationManager.IMPORTANCE_HIGH)
                .apply { description = "Live audio offered by your computers" }
        )
        fun action(act: String, code: Int) = PendingIntent.getService(
            this, code, Intent(this, PlaybackService::class.java).setAction(act).putExtra(EXTRA_STREAM, ask.stream),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = androidx.core.app.NotificationCompat.Builder(this, ECHO_CHANNEL)
            .setSmallIcon(pe.boniface.medu.R.drawable.ic_notification)
            .setContentTitle("Echo from ${ask.from}")
            .setContentText("Hear what ${ask.from} is playing, over your music")
            .setPriority(androidx.core.app.NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .addAction(0, "Listen", action(ACTION_ECHO_LISTEN, 1))
            .addAction(0, "Ignore", action(ACTION_ECHO_IGNORE, 2))
            .build()
        runCatching { nm.notify(ECHO_NOTIFICATION, n) }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /**
     * The media notification, with a status bar icon for what plays: the Radio icon on a station
     * (this phone's, or the one the device it controls is tuned to), the Mix icon in a Mix, and
     * the app's own otherwise. White on transparent, as small icons must be.
     */
    private inner class KindIcons : androidx.media3.session.MediaNotification.Provider {
        private val inner by lazy { androidx.media3.session.DefaultMediaNotificationProvider(this@PlaybackService) }
        var icon = pe.boniface.medu.R.drawable.ic_notification

        override fun createNotification(
            mediaSession: MediaSession,
            customLayout: com.google.common.collect.ImmutableList<androidx.media3.session.CommandButton>,
            actionFactory: androidx.media3.session.MediaNotification.ActionFactory,
            onNotificationChangedCallback: androidx.media3.session.MediaNotification.Provider.Callback,
        ): androidx.media3.session.MediaNotification {
            inner.setSmallIcon(icon)
            // The cover arriving later: Media3 would decide about the foreground again by itself, and
            // let go of it while paused. Asked again here instead (the cover is at hand by then).
            return inner.createNotification(mediaSession, customLayout, actionFactory) { refreshNotification() }
        }

        override fun handleCustomCommand(session: MediaSession, action: String, extras: android.os.Bundle): Boolean =
            inner.handleCustomCommand(session, action, extras)
    }

    private val notifications by lazy { KindIcons() }

    private fun smallIcon(): Int {
        val s = app.player.state.value
        val station = app.fm.isLive || s.remote?.fm != null || (s.remote == null && s.resume?.fm != null)
        return when {
            station -> pe.boniface.medu.R.drawable.ic_notification_radio
            s.radio || s.source?.kind == "Mix" -> pe.boniface.medu.R.drawable.ic_notification_mix
            else -> pe.boniface.medu.R.drawable.ic_notification
        }
    }

    /** When local playback last paused (elapsed ms). */
    private var pausedAt = 0L
    private var reachableEnd: Job? = null

    /**
     * Stay a foreground service for a while after pausing, while other devices may control this
     * phone. Without one, Android cuts a background app's network (Android 15: APP_BACKGROUND;
     * earlier: Doze), and the desktop can no longer reach the phone to move the music here.
     */
    private fun stayReachable(): Boolean {
        if (!::exo.isInitialized) return false
        val s = app.store.settings.value
        if (!s.allowRemote || s.offline || !app.medu.value) return false
        // Playing, listening to Echo, or recently paused / used: other devices may want this phone.
        if (exo.playWhenReady || EchoHub.live.value.isNotEmpty()) return true
        return SystemClock.elapsedRealtime() - lastUse() < REACHABLE_MS
    }

    private fun lastUse() = maxOf(pausedAt, app.uiSeenAt.value, createdAt)
    private val createdAt = SystemClock.elapsedRealtime()

    /** Re-decide foreground now, and once more when the reachable window ends. */
    private fun recheckReachable() {
        refreshNotification()
        app.connect.setReachable(stayReachable())
        reachableEnd?.cancel()
        reachableEnd = main.launch {
            delay((lastUse() + REACHABLE_MS - SystemClock.elapsedRealtime()).coerceAtLeast(0) + 1_000)
            // Long enough: let Android treat the idle player as idle again.
            refreshNotification()
            app.connect.setReachable(stayReachable())
        }
    }

    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        val stay = stayReachable()
        // Music that just moved away leaves the player stopped for a moment (or for good, with
        // nothing to follow). Media3 would take the notification down and the service out of the
        // foreground, and with the screen off Android never lets it back in: the next music sent
        // here crashed the app (2026-12-18 01:21:14). What is up stays up until there is more to show.
        val empty = session.player.mediaItemCount == 0 || session.player.playbackState == Player.STATE_IDLE
        if (stay && empty) return
        super.onUpdateNotification(session, startInForegroundRequired || stay)
    }

    /**
     * Show the notification as things are now. Android may refuse the foreground to an app out of
     * sight; Media3 allows for that in its own updates, this does in ours.
     */
    private fun refreshNotification() {
        val s = session ?: return
        try {
            onUpdateNotification(s, false)
        } catch (e: IllegalStateException) {
            if (android.os.Build.VERSION.SDK_INT < 31 || e !is android.app.ForegroundServiceStartNotAllowedException) throw e
            android.util.Log.w("MEDU", "Not allowed in the foreground now (${e.message})")
        }
    }

    private fun pausedLocally() {
        pausedAt = SystemClock.elapsedRealtime()
        recheckReachable()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = if (::exo.isInitialized) exo else session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        if (app.localPlayer === exo) app.localPlayer = null
        remote?.close()
        remote = null
        app.remoteLink = null
        app.connect.setReachable(false)
        echo?.close()
        echo = null
        volumeWatch?.let(contentResolver::unregisterContentObserver)
        volumeWatch = null
        volumeReceiver?.let { runCatching { unregisterReceiver(it) } }
        volumeReceiver = null
        session?.run {
            app.places.keep(exo)
            save(exo)
            // On the way out: the queue and places are on disk before the service is gone.
            app.store.flush()
            app.fm.detach(exo)
            exo.release()
            release()
        }
        static?.close()
        static = null
        overPlayer?.release()
        overPlayer = null
        crossfader?.release()
        crossfader = null
        tailPlayer?.release()
        tailPlayer = null
        session = null
        io.cancel()
        main.cancel()
        super.onDestroy()
    }

    /** [t]'s own level: its normalization gain, when that is on and the server measured it. */
    private fun normalLevel(t: Track?): Float {
        val gain = t?.gainDb
        return if (app.store.settings.value.normalize && gain != null) 10f.pow(gain / 20f).coerceIn(0.05f, 1f) else 1f
    }

    private fun save(player: Player) {
        if (app.backend.value == null) return
        app.store.saveQueue(queueLibrary, snapshot(player))
    }

    /**
     * The queue to keep. While a station is live: its songs, marked as the station's. Otherwise
     * a station's songs (left between stations) are never kept: they would come back as ordinary songs.
     */
    private fun snapshot(player: Player): SavedQueue = Fm.savedQueue(
        (0 until player.mediaItemCount).map { player.getMediaItemAt(it) }, player.currentMediaItemIndex, player.currentPosition,
        app.fm.tuned, app.player.radioSnapshot(),
    ).let { it.copy(source = if (it.fm == null) app.player.local.source else null) }

    private var saving: Job? = null

    /**
     * Saves the queue once things settle, encoding it off the main thread: doing it on every
     * track change stalled the UI (the mini player's slide froze, then jumped).
     */
    private fun saveSoon(player: Player) {
        if (app.backend.value == null) return
        saving?.cancel()
        saving = main.launch {
            delay(1500)
            val q = snapshot(player)
            val lib = queueLibrary
            io.launch { app.store.saveQueue(lib, q) }
        }
    }

    /** Reports playback to the server, applies loudness levels and keeps the saved queue fresh. */
    private inner class Reporter(private val player: ExoPlayer) : Player.Listener {
        private var current: Track? = null
        private var lastPos = 0L
        private var ticker: Job? = null
        private var pending: Job? = null
        /** The track a start report went out for; Jellyfin only keeps the queue from start reports. */
        private var started: String? = null
        private val audio = getSystemService(android.media.AudioManager::class.java)

        /** Volume, repeat, shuffle, the queue and the FM station tuned to, sent with each report. */
        fun playState(): PlayState {
            val max = audio.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
            val step = audio.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
            val muted = android.os.Build.VERSION.SDK_INT >= 23 && audio.isStreamMute(android.media.AudioManager.STREAM_MUSIC)
            return PlayState(
                volume = volumePercent(step, max),
                muted = muted,
                repeatMode = player.repeatMode,
                shuffle = app.player.state.value.shuffle,
                queue = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId },
                index = player.currentMediaItemIndex.coerceAtLeast(0),
                // Tuned to a station (its songs, even while it is still coming in): reported as live radio.
                fm = app.fm.tuned,
                radio = if (app.fm.tuned == null) app.player.radioSnapshot() else null,
            )
        }

        /** Report now-ish: at most one report every 300 ms, so a burst of changes sends one. */
        fun requestReport() {
            if (pending?.isActive == true) return
            pending = main.launch {
                delay(300)
                val b = app.backend.value ?: return@launch
                val id = player.currentMediaItem?.mediaId ?: run {
                    android.util.Log.d("MEDU", "Report skipped: nothing loaded")
                    return@launch
                }
                if (player.playbackState == Player.STATE_IDLE) {
                    android.util.Log.d("MEDU", "Report skipped: player idle")
                    return@launch
                }
                val pos = player.currentPosition
                val paused = !meantToPlay()
                val state = playState()
                ReportLane.send { b.reportProgress(id, pos, paused, state) }
            }
        }

        override fun onRepeatModeChanged(repeatMode: Int) = requestReport()

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val prev = current
            val prevPos = lastPos
            current = mediaItem?.let(PlayerConnection::trackOf)
            lastPos = 0
            applyGain()
            val backend = app.backend.value ?: return
            val next = current
            val state = playState()
            // Read on the main thread: ExoPlayer throws when touched from `io`, and runCatching
            // hid that, so no start report went out and other devices saw the new track only
            // at the next 10 s progress tick.
            val playing = player.playWhenReady
            if (prev != null) ReportLane.send { backend.reportStopped(prev.id, prevPos) }
            if (next != null && playing) ReportLane.send { backend.reportStart(next.id, state) }
            started = if (next != null && playing) next.id else null
            saveSoon(player)
        }

        /**
         * The loudness level, times how far FM turns the music up under its static, times how far
         * it is turned down under an over item, times how far it has come in over a crossfade, times
         * the picked output's own volume.
         */
        fun applyGain() {
            player.volume = normalLevel(current) * app.fm.music.value * app.fm.duck.value * (crossfader?.incoming ?: 1f) * app.output.gain.value
        }

        /**
         * Playing as far as anyone else can tell: asked to play and not at the end. Buffering, a
         * crossfade's seek or a station coming back in are not a pause; reported as one, the
         * server saw this phone stop and start again on every stall and handed the active
         * device back and forth.
         */
        fun meantToPlay(): Boolean = player.playWhenReady &&
            player.playbackState != Player.STATE_ENDED && player.playbackState != Player.STATE_IDLE

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val t = current ?: player.currentMediaItem?.let(PlayerConnection::trackOf)?.also { current = it }
            lastPos = player.currentPosition
            saveSoon(player)
            // A stall while meant to play: nothing changed for anyone else, and the 10 s reports go on.
            if (!isPlaying && meantToPlay() && ticker?.isActive == true) return
            ticker?.cancel()
            if (isPlaying) {
                applyGain()
                ticker = main.launch {
                    while (isActive) {
                        delay(10_000)
                        lastPos = player.currentPosition
                        app.places.keep(player)
                        val b = app.backend.value
                        val id = current?.id
                        val state = playState()
                        val pos = lastPos
                        if (b != null && id != null) ReportLane.send { b.reportProgress(id, pos, false, state) }
                        saveSoon(player)
                    }
                }
            }
            val backend = app.backend.value ?: return
            t ?: return
            val pos = lastPos
            val state = playState()
            if (isPlaying && started != t.id) {
                // Loaded paused (a restored queue, or a play command from another device) and now playing.
                started = t.id
                ReportLane.send { backend.reportStart(t.id, state); backend.reportProgress(t.id, pos, false, state) }
                return
            }
            val paused = !isPlaying
            ReportLane.send { backend.reportProgress(t.id, pos, paused = paused, state = state) }
        }

        override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
            lastPos = if (old.mediaItemIndex == new.mediaItemIndex) new.positionMs else old.positionMs
            if (reason == Player.DISCONTINUITY_REASON_SEEK) requestReport()
        }

        override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                saveSoon(player)
                requestReport()
            }
        }
    }

    companion object {
        const val ECHO_LEAVE = "pe.boniface.medu.ECHO_LEAVE"
        private const val ACTION_ECHO_LISTEN = "pe.boniface.medu.ECHO_LISTEN"
        private const val ACTION_ECHO_IGNORE = "pe.boniface.medu.ECHO_IGNORE"
        private const val EXTRA_STREAM = "stream"
        private const val ECHO_CHANNEL = "echo"
        private const val ECHO_NOTIFICATION = 7301
        private var shared: SimpleCache? = null

        @Synchronized
        fun cache(service: android.content.Context): SimpleCache = shared ?: SimpleCache(
            service.cacheDir.resolve("audio"),
            LeastRecentlyUsedCacheEvictor(1024L * 1024 * 1024),
            StandaloneDatabaseProvider(service),
        ).also { shared = it }

    }
}

/**
 * The player the media session (the notification, the lock screen, Bluetooth and headset buttons,
 * and the app's own controller) drives. While an FM station is live, Next and Previous scan the
 * dial, there is no seeking, shuffle or repeat, and Play goes back to what is on air. Long tracks
 * keep their place when the queue is replaced.
 */
@UnstableApi
private class SessionPlayer(private val exo: ExoPlayer, private val app: pe.boniface.medu.app.AppContainer) : androidx.media3.common.ForwardingPlayer(exo) {
    private val listeners = java.util.concurrent.CopyOnWriteArraySet<Player.Listener>()

    init {
        exo.addListener(object : Player.Listener {
            // The player's own change of commands reaches controllers unaltered: correct it straight after.
            override fun onAvailableCommandsChanged(availableCommands: Player.Commands) {
                if (app.fm.isLive) android.os.Handler(android.os.Looper.getMainLooper()).post { commandsChanged() }
            }

            // The other output's media volume moved: the session goes on showing the picked one's.
            override fun onDeviceVolumeChanged(volume: Int, muted: Boolean) {
                if (app.output.offRoute.value) android.os.Handler(android.os.Looper.getMainLooper()).post { deviceChanged() }
            }
        })
    }

    override fun addListener(listener: Player.Listener) {
        super.addListener(listener)
        listeners += listener
    }

    override fun removeListener(listener: Player.Listener) {
        super.removeListener(listener)
        listeners -= listener
    }

    override fun getAvailableCommands(): Player.Commands {
        val commands = super.getAvailableCommands().let {
            if (!app.output.offRoute.value) it else it.buildUpon().addAll(
                Player.COMMAND_GET_DEVICE_VOLUME, Player.COMMAND_SET_DEVICE_VOLUME, Player.COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
                Player.COMMAND_ADJUST_DEVICE_VOLUME, Player.COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
            ).build()
        }
        if (!app.fm.isLive) return commands
        return commands.buildUpon()
            .addAll(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
            .removeAll(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SEEK_BACK, Player.COMMAND_SEEK_FORWARD, Player.COMMAND_SET_REPEAT_MODE, Player.COMMAND_SET_SHUFFLE_MODE)
            .build()
    }

    override fun isCommandAvailable(command: Int): Boolean = availableCommands.contains(command)

    // What Android's media controls show as the bar. A song: its length, also while the next one
    // loads (its known length, so the bar never goes and comes back on a skip). A live station:
    // the item on air, and how far the station's clock is into it, so the bar moves with the
    // station and starts again with each item; none while tuning in. The app reads its own
    // lengths and shows a station as live, so its screens are unchanged.
    override fun getDuration(): Long = sessionDuration(onAir(), super.getDuration(), trackLength())
    override fun getContentDuration(): Long = duration
    override fun getCurrentPosition(): Long = sessionPosition(onAir(), super.getCurrentPosition())
    override fun getContentPosition(): Long = currentPosition

    private fun onAir(): OnAirProgress? = if (app.fm.isLive) app.fm.onAirProgress() ?: NO_BAR else null
    private fun trackLength(): Long? = currentMediaItem?.let(PlayerConnection::trackOf)?.durationMs
    override fun isCurrentMediaItemLive(): Boolean = app.fm.isLive || super.isCurrentMediaItemLive()
    override fun isCurrentMediaItemDynamic(): Boolean = app.fm.isLive || super.isCurrentMediaItemDynamic()
    override fun isCurrentMediaItemSeekable(): Boolean = !app.fm.isLive && super.isCurrentMediaItemSeekable()

    /** On a live station, the line under the song also names the station ("Artist · 92.3 Bravo"), as the player shows it. */
    override fun getMediaMetadata(): androidx.media3.common.MediaMetadata {
        val all = super.getMediaMetadata()
        if (!app.fm.isLive) return all
        // No length from the metadata either (the platform session would take it instead of the on-air one).
        val m = if (all.durationMs == null) all else all.buildUpon().setDurationMs(null).build()
        val name = app.fm.ui.value.name.takeIf { it.isNotBlank() } ?: return m
        val artist = m.artist?.toString()?.takeIf { it.isNotBlank() }
        return m.buildUpon().setArtist(if (artist == null) name else "$artist · $name").setStation(name).build()
    }

    /** Went live or off, or to another station: controllers read the length and the lines again. */
    fun liveChanged() {
        val metadata = mediaMetadata
        val events = Player.Events(androidx.media3.common.FlagSet.Builder().add(Player.EVENT_MEDIA_METADATA_CHANGED).build())
        for (l in listeners) {
            l.onMediaMetadataChanged(metadata)
            l.onEvents(this, events)
        }
    }

    /** FM went live or off: controllers learn which buttons work now. */
    fun commandsChanged() {
        val commands = availableCommands
        val events = Player.Events(androidx.media3.common.FlagSet.Builder().add(Player.EVENT_AVAILABLE_COMMANDS_CHANGED).build())
        for (l in listeners) {
            l.onAvailableCommandsChanged(commands)
            l.onEvents(this, events)
        }
    }

    /**
     * The picked output's own volume (see OutputVolume) while Android's media volume belongs to
     * another output. Remote, as far as the system is concerned, so its keys and slider come here.
     */
    override fun getDeviceInfo(): androidx.media3.common.DeviceInfo =
        if (!app.output.offRoute.value) super.getDeviceInfo()
        else androidx.media3.common.DeviceInfo.Builder(androidx.media3.common.DeviceInfo.PLAYBACK_TYPE_REMOTE).setMaxVolume(app.output.steps).build()
    override fun getDeviceVolume(): Int = if (app.output.offRoute.value) app.output.level.value else super.getDeviceVolume()
    override fun isDeviceMuted(): Boolean = if (app.output.offRoute.value) app.output.level.value == 0 else super.isDeviceMuted()
    override fun setDeviceVolume(volume: Int) = if (app.output.offRoute.value) app.output.set(volume) else super.setDeviceVolume(volume)
    override fun setDeviceVolume(volume: Int, flags: Int) = if (app.output.offRoute.value) app.output.set(volume) else super.setDeviceVolume(volume, flags)
    override fun increaseDeviceVolume() { if (app.output.offRoute.value) app.output.step(1) else super.increaseDeviceVolume() }
    override fun increaseDeviceVolume(flags: Int) { if (app.output.offRoute.value) app.output.step(1) else super.increaseDeviceVolume(flags) }
    override fun decreaseDeviceVolume() { if (app.output.offRoute.value) app.output.step(-1) else super.decreaseDeviceVolume() }
    override fun decreaseDeviceVolume(flags: Int) { if (app.output.offRoute.value) app.output.step(-1) else super.decreaseDeviceVolume(flags) }

    /** The output, or its volume, changed: controllers (and the system) learn the new one. */
    fun deviceChanged() {
        val info = deviceInfo
        val volume = deviceVolume
        val muted = isDeviceMuted
        val events = Player.Events(
            androidx.media3.common.FlagSet.Builder().addAll(Player.EVENT_DEVICE_INFO_CHANGED, Player.EVENT_DEVICE_VOLUME_CHANGED).build()
        )
        for (l in listeners) {
            l.onDeviceInfoChanged(info)
            l.onDeviceVolumeChanged(volume, muted)
            l.onEvents(this, events)
        }
    }

    override fun seekToNext() = if (app.fm.skipsStations()) app.fm.scan(true) else super.seekToNext()
    override fun seekToNextMediaItem() = if (app.fm.skipsStations()) app.fm.scan(true) else super.seekToNextMediaItem()
    override fun seekToPrevious() = if (app.fm.skipsStations()) app.fm.scan(false) else super.seekToPrevious()
    override fun seekToPreviousMediaItem() = if (app.fm.skipsStations()) app.fm.scan(false) else super.seekToPreviousMediaItem()
    override fun seekTo(positionMs: Long) { if (!app.fm.isLive) super.seekTo(positionMs) }
    override fun seekTo(mediaItemIndex: Int, positionMs: Long) { if (!app.fm.isLive) super.seekTo(mediaItemIndex, positionMs) }
    override fun seekBack() { if (!app.fm.isLive) super.seekBack() }
    override fun seekForward() { if (!app.fm.isLive) super.seekForward() }
    override fun setRepeatMode(repeatMode: Int) { if (!app.fm.isLive) super.setRepeatMode(repeatMode) }
    override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) { if (!app.fm.isLive) super.setShuffleModeEnabled(shuffleModeEnabled) }

    override fun play() {
        // A station on its way here is what plays, never the song from before it.
        if (app.fm.arrive(paused = false)) return
        // A station paused for a while: back to what is on air now.
        if (app.fm.resumes()) return
        super.play()
    }

    override fun pause() {
        if (!app.fm.arrive(paused = true)) app.fm.quiet()
        super.pause()
    }

    override fun setPlayWhenReady(playWhenReady: Boolean) = if (playWhenReady) play() else pause()

    override fun setMediaItems(mediaItems: MutableList<MediaItem>) { app.places.keep(exo); super.setMediaItems(mediaItems) }
    override fun setMediaItems(mediaItems: MutableList<MediaItem>, resetPosition: Boolean) { app.places.keep(exo); super.setMediaItems(mediaItems, resetPosition) }
    override fun setMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long) { app.places.keep(exo); super.setMediaItems(mediaItems, startIndex, startPositionMs) }
    override fun clearMediaItems() { app.places.keep(exo); super.clearMediaItems() }
    override fun stop() { app.places.keep(exo); super.stop() }
}

/** Reads file:// URIs (downloads) directly and everything else through the streaming cache. */
@UnstableApi
private class LocalOrStreamed(private val local: DataSource, private val remote: DataSource) : DataSource {
    private var current: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        local.addTransferListener(transferListener)
        remote.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val source = if (dataSpec.uri.scheme == "file") local else remote
        current = source
        return source.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = current!!.read(buffer, offset, length)

    override fun getUri(): android.net.Uri? = current?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = current?.responseHeaders ?: emptyMap()

    override fun close() {
        try {
            current?.close()
        } finally {
            current = null
        }
    }
}

/** How long a paused phone stays reachable for other devices (as Spotify keeps its notification). */
private const val REACHABLE_MS = 30 * 60_000L

/** Live, with nothing on air to show (tuning in, static, off the plan): no bar. */
private val NO_BAR = OnAirProgress(-1L, 0L)

/**
 * The length Android's media controls get: on a live station ([onAir] non-null) the item on air's,
 * or none; otherwise the player's, or while it doesn't know yet (the next song loading), the
 * song's known length.
 */
internal fun sessionDuration(onAir: OnAirProgress?, player: Long, track: Long?): Long = when {
    onAir != null -> if (onAir.lengthMs > 0) onAir.lengthMs else C.TIME_UNSET
    player != C.TIME_UNSET && player > 0 -> player
    track != null && track > 0 -> track
    else -> player
}

/** The position they get: on a live station, how far the station's clock is into the item on air. */
internal fun sessionPosition(onAir: OnAirProgress?, player: Long): Long =
    if (onAir != null && onAir.lengthMs > 0) onAir.positionMs else player

