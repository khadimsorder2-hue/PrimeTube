package com.github.libretube.services

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.app.Notification
import android.app.PendingIntent
import androidx.annotation.CallSuper
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.app.PendingIntentCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.core.os.postDelayed
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.Log
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaStyleNotificationHelper
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.github.libretube.R
import com.github.libretube.LibreTubeApp.Companion.PLAYER_CHANNEL_NAME
import com.github.libretube.api.JsonHelper
import com.github.libretube.api.obj.Segment
import com.github.libretube.constants.IntentData
import com.github.libretube.enums.NotificationId
import com.github.libretube.enums.PlayerCommand
import com.github.libretube.enums.PlayerEvent
import com.github.libretube.enums.SbSkipOptions
import com.github.libretube.extensions.TAG
import com.github.libretube.extensions.parcelableExtra
import com.github.libretube.extensions.seekBy
import com.github.libretube.extensions.toastFromMainThread
import com.github.libretube.extensions.updateParameters
import android.media.audiofx.LoudnessEnhancer
import com.github.libretube.constants.PreferenceKeys
import com.github.libretube.helpers.PlayerHelper
import com.github.libretube.helpers.PreferenceHelper
import com.github.libretube.helpers.PlayerHelper.getCurrentSegment
import com.github.libretube.ui.activities.MainActivity
import com.github.libretube.util.DefaultTrackSelectorWithAudioQualitySupport
import com.github.libretube.util.NowPlayingNotification
import com.github.libretube.util.PauseableTimer
import com.github.libretube.util.PlayingQueue
import com.github.libretube.util.PlayingQueueMode
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@UnstableApi
abstract class AbstractPlayerService : MediaLibraryService(), MediaLibrarySession.Callback {
    private var mediaLibrarySession: MediaLibrarySession? = null
    var exoPlayer: ExoPlayer? = null

    /**
     * PrimeTube: subclass hook - cancel recovery coroutines in [onDestroy] so
     * nothing touches the released player afterwards.
     */
    open fun cleanupRecovery() {}

    private var notificationProvider: NowPlayingNotification? = null
    var trackSelector: DefaultTrackSelector? = null

    /**
     * PrimeTube: receives the playback actions (previous / rewind / play-pause /
     * forward / next) of our own full foreground notification
     */
    private var foregroundActionReceiver: BroadcastReceiver? = null

    lateinit var videoId: String

    /** PrimeTube: lateinit checks must live in this class (inherited lateinit
     * properties cannot be checked with ::videoId.isInitialized outside). */
    protected fun isVideoIdReady(): Boolean = ::videoId.isInitialized

    var isTransitioning = false
        protected set

    val handler = Handler(Looper.getMainLooper())

    private val watchPositionTimer = PauseableTimer(
        onTick = ::saveWatchPosition,
        delayMillis = PlayerHelper.WATCH_POSITION_TIMER_DELAY_MS
    )

    // SponsorBlock Segment data
    private var sponsorBlockAutoSkip = true
    protected val sponsorBlockConfig = PlayerHelper.getSponsorBlockCategories()
    private var sponsorBlockSegments = listOf<Segment>()

    /**
     * Whether the service should automatically play the next video after the current video finished.
     *
     * If set to `false`, the player UI views have to handle autoplay themselves.
     */
    protected var shouldHandleAutoplay = true

    /**
     * PrimeTube: set by OnlinePlayerService while an automatic source-error
     * recovery is in flight - the raw "Source error" toast stays hidden then.
     */
    @Volatile
    protected var isPrimeRecovering = false

    /** PrimeTube: native Android LoudnessEnhancer for boosting quiet YouTube videos (0..15 dB). */
    private var loudnessEnhancer: LoudnessEnhancer? = null
    private var loudnessSessionId: Int = C.AUDIO_SESSION_ID_UNSET

    private val playerListener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            super.onIsPlayingChanged(isPlaying)

            // Start or pause watch position timer
            if (isPlaying) {
                watchPositionTimer.resume()
            } else {
                watchPositionTimer.pause()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            // show a toast on errors - unless an automatic recovery is active
            if (!isPrimeRecovering) {
                toastFromMainThread(error.localizedMessage.orEmpty())
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            super.onPlaybackStateChanged(playbackState)

            when (playbackState) {
                Player.STATE_ENDED -> {
                    saveWatchPosition()
                }

                Player.STATE_READY -> {
                    isTransitioning = false
                    applyVolumeBoost(PreferenceHelper.getInt(PreferenceKeys.VOLUME_BOOST_DB, 0))
                }
            }
        }
    }

    override fun onCustomCommand(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        customCommand: SessionCommand,
        args: Bundle
    ): ListenableFuture<SessionResult> {
        when (customCommand.customAction) {
            START_SERVICE_ACTION -> {
                PlayingQueue.queueMode =
                    if (isOfflinePlayer) PlayingQueueMode.OFFLINE else PlayingQueueMode.ONLINE

                CoroutineScope(Dispatchers.IO).launch {
                    onServiceCreated(args)
                    withContext(Dispatchers.Main) {
                        updateNotification()
                    }

                    if (::videoId.isInitialized) startPlayback()
                }
            }

            STOP_SERVICE_ACTION -> {
                onDestroy()
            }

            RUN_PLAYER_COMMAND_ACTION -> {
                runPlayerCommand(args)
            }
        }

        return super.onCustomCommand(session, controller, customCommand, args)
    }

    open fun runPlayerCommand(args: Bundle) {
        when {
            args.containsKey(PlayerCommand.SKIP_SILENCE.name) -> exoPlayer?.skipSilenceEnabled =
                args.getBoolean(PlayerCommand.SKIP_SILENCE.name)

            args.containsKey(PlayerCommand.SET_VOLUME_BOOST.name) -> {
                applyVolumeBoost(args.getInt(PlayerCommand.SET_VOLUME_BOOST.name, 0))
            }

            args.containsKey(PlayerCommand.SET_VIDEO_TRACK_TYPE_DISABLED.name) -> trackSelector?.updateParameters {
                setTrackTypeDisabled(
                    C.TRACK_TYPE_VIDEO,
                    args.getBoolean(PlayerCommand.SET_VIDEO_TRACK_TYPE_DISABLED.name)
                )
            }

            args.containsKey(PlayerCommand.SET_AUDIO_ROLE_FLAGS.name) -> {
                trackSelector?.updateParameters {
                    setPreferredAudioRoleFlags(args.getInt(PlayerCommand.SET_AUDIO_ROLE_FLAGS.name))
                }
            }

            args.containsKey(PlayerCommand.SET_AUDIO_LANGUAGE.name) -> {
                trackSelector?.updateParameters {
                    setPreferredAudioLanguage(args.getString(PlayerCommand.SET_AUDIO_LANGUAGE.name))
                }
            }

            args.containsKey(PlayerCommand.SET_RESOLUTION.name) -> {
                val resolution = args.getInt(PlayerCommand.SET_RESOLUTION.name)
                trackSelector?.updateParameters {
                    setMinVideoSize(Int.MIN_VALUE, resolution)
                    setMaxVideoSize(Int.MAX_VALUE, resolution)
                }
                // PrimeTube: if the loaded source cannot provide the exact
                // quality the user picked, rebuild from a fuller source
                // (official DASH carries every adaptive format) so the
                // selected quality actually plays instead of staying "limited"
                val exo = exoPlayer
                if (resolution != Int.MAX_VALUE && exo != null) {
                    val hasExact = exo.currentTracks.groups.any { group ->
                        (0 until group.length).any {
                            group.getTrackFormat(it).height == resolution
                        }
                    }
                    if (!hasExact) primeOnQualityEscalationNeeded(resolution)
                }
                // PrimeTube: some sources (e.g. SABR) ADVERTISE every quality
                // in their track list but quietly keep delivering a lower one.
                // A short verification pass catches that case and escalates.
                primeOnQualitySelected(resolution)
            }

            args.containsKey(PlayerCommand.SET_CAPTION_TRACK.name) -> {
                val exoPlayer = exoPlayer ?: return

                val captionId = args.getString(PlayerCommand.SET_CAPTION_TRACK.name)
                val caption = PlayerHelper.getCaptionTracks(exoPlayer).firstOrNull { it.id == captionId }

                trackSelector?.updateParameters {
                    val enableCaptions = caption != null

                    if (enableCaptions) {
                        setPreferredTextRoleFlags(caption.roleFlags)
                        setPreferredTextLanguage(caption.language)
                    }

                    setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !enableCaptions)
                }
            }

            args.containsKey(PlayerCommand.PLAY_VIDEO_BY_ID.name) -> {
                navigateVideo(args.getString(PlayerCommand.PLAY_VIDEO_BY_ID.name) ?: return)
            }

            args.containsKey(PlayerCommand.TOGGLE_AUDIO_ONLY_MODE.name) -> {
                isAudioOnlyPlayer = args.getBoolean(PlayerCommand.TOGGLE_AUDIO_ONLY_MODE.name)
                trackSelector?.updateParameters {
                    setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, isAudioOnlyPlayer)
                }
                updateNotification()
            }

            args.containsKey(PlayerCommand.SET_SB_AUTO_SKIP_ENABLED.name) -> {
                sponsorBlockAutoSkip = args.getBoolean(PlayerCommand.SET_SB_AUTO_SKIP_ENABLED.name)
            }

            args.containsKey(PlayerCommand.SET_AUTOPLAY_COUNTDOWN_ENABLED.name) -> {
                shouldHandleAutoplay =
                    !args.getBoolean(PlayerCommand.SET_AUTOPLAY_COUNTDOWN_ENABLED.name)
            }
        }
    }

    /**
     * Clear the currently playing video and start playing the new provided [videoId]
     *
     * If overriding, clearing old data must be done BEFORE calling [super.navigateVideo()]!
     */
    @CallSuper
    open fun navigateVideo(videoId: String) {
        sponsorBlockSegments = emptyList()

        updatePlaylistMetadata {
            setExtras(bundleOf(IntentData.videoId to videoId))
        }

        exoPlayer?.clearMediaItems()

        this.videoId = videoId

        CoroutineScope(Dispatchers.IO).launch {
            startPlayback()
        }
    }

    protected fun setSponsorBlockSegments(segments: List<Segment>) {
        sponsorBlockSegments = segments
        if (!PlayerHelper.sponsorBlockEnabled) return

        updatePlaylistMetadata {
            // JSON-encode as work-around for https://github.com/androidx/media/issues/564
            val segments = JsonHelper.json.encodeToString(sponsorBlockSegments)
            setExtras(bundleOf(IntentData.segments to segments))
        }

        checkForSegments()
    }

    /**
     * Check for SponsorBlock segments. This method automatically schedules itself to repeat every
     * 100ms using [handler], so it's not needed to schedule it manually.
     */
    private fun checkForSegments() {
        handler.postDelayed(this::checkForSegments, 100)

        val (currentSegment, sbSkipOption) = exoPlayer?.getCurrentSegment(
            sponsorBlockSegments,
            sponsorBlockConfig
        ) ?: return

        if (sbSkipOption in arrayOf(SbSkipOptions.AUTOMATIC, SbSkipOptions.AUTOMATIC_ONCE) && sponsorBlockAutoSkip) {
            exoPlayer?.seekTo(currentSegment.segmentStartAndEnd.second.toLong() * 1000)
            currentSegment.skipped = true

            if (PlayerHelper.sponsorBlockNotifications) toastFromMainThread(R.string.segment_skipped)
        }
    }

    protected fun updatePlaylistMetadata(updateAction: MediaMetadata.Builder.() -> Unit) {
        handler.post {
            exoPlayer?.playlistMetadata = MediaMetadata.Builder()
                .apply(updateAction)
                // send a unique timestamp to notify that the metadata changed, even if playing the same video twice
                .setTrackNumber(System.currentTimeMillis().mod(Int.MAX_VALUE))
                .build()
        }
    }

    private fun handlePlayerAction(event: PlayerEvent) {
        if (PlayerHelper.handlePlayerAction(exoPlayer ?: return, event)) return

        when (event) {
            PlayerEvent.Next -> {
                navigateVideo(PlayingQueue.getNext() ?: return)
            }

            PlayerEvent.Prev -> {
                navigateVideo(PlayingQueue.getPrev() ?: return)
            }

            PlayerEvent.Stop -> {
                onDestroy()
            }

            else -> Unit
        }
    }

    /**
     * Trigger a notification update with an updated PendingIntent.
     */
    private fun updateNotification() {
        notificationProvider?.notificationIntent = buildNotificationIntent()
        triggerNotificationUpdate()
    }

    abstract val isOfflinePlayer: Boolean
    var isAudioOnlyPlayer: Boolean = false

    val watchPositionsEnabled
        get() =
            (PlayerHelper.watchPositionsAudio && isAudioOnlyPlayer) || (PlayerHelper.watchPositionsVideo && !isAudioOnlyPlayer)

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        mediaLibrarySession

    override fun onCreate() {
        super.onCreate()

        notificationProvider = NowPlayingNotification(this)
        setMediaNotificationProvider(notificationProvider!!)

        registerForegroundActionReceiver()

        createPlayerAndMediaSession()
    }

    /**
     * PrimeTube: every start of this service through Context.startForegroundService() (media
     * button PendingIntents from the playback notification / PiP window actions go through it)
     * REQUIRES Service.startForeground() to be called afterwards - even when the service is
     * already in the foreground and even while playback is active. media3 only posts its
     * playback notification at its own discretion, which leaves a window in which the system
     * kills the whole process with
     * "RemoteServiceException: Context.startForegroundService() did not then call
     * Service.startForeground()" - the PiP window freezes and the screen locks shortly after.
     *
     * Therefore ALWAYS promote the service to the foreground here, with a placeholder
     * notification using the same notification id as the media3 provider, so it is seamlessly
     * replaced as soon as the real playback notification is posted.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        promiseForeground()
        // PrimeTube: PiP remote actions - while in picture-in-picture the
        // system consumes every tap on the window itself, so the system PiP
        // menu is the only reliable touch surface. The actions fire the
        // service directly; the service owns the player, so the commands
        // always land on the right (main) thread.
        when (intent?.action) {
            PRIME_PIP_PLAY_PAUSE -> runCatching {
                exoPlayer?.let { player ->
                    if (player.isPlaying) player.pause() else player.play()
                }
            }
            // PrimeTube: the PiP menu is now prev / play-pause / next - the
            // 10s seek buttons are gone, the middle row jumps the queue
            PRIME_PIP_NEXT -> runCatching { handlePlayerAction(PlayerEvent.Next) }
            PRIME_PIP_PREV -> runCatching { handlePlayerAction(PlayerEvent.Prev) }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    /**
     * PrimeTube: the user picked a video quality that the currently loaded
     * source cannot provide. Subclasses may rebuild their source from a
     * fuller pipeline (e.g. the official DASH manifest) and re-apply the
     * track selection parameters so the chosen quality actually plays.
     */
    open fun primeOnQualityEscalationNeeded(@Suppress("UNUSED_PARAMETER") requestedHeight: Int) = Unit

    /**
     * PrimeTube: the user picked a video quality. Subclasses may verify a
     * moment later that the picked height is actually being delivered and
     * escalate if it is not.
     */
    open fun primeOnQualitySelected(@Suppress("UNUSED_PARAMETER") requestedHeight: Int) = Unit

    private fun promiseForeground() {
        runCatching {
            ServiceCompat.startForeground(
                this,
                NotificationId.PLAYER_PLAYBACK.id,
                buildForegroundNotification(),
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                } else {
                    0
                }
            )
        }
    }

    /**
     * PrimeTube: build a FULL media notification for the startForeground promise.
     *
     * Previously this was a bare "info only" placeholder which was then NOT always
     * replaced by media3's own notification (e.g. after media button events), leaving
     * the user with a notification without any controls. This one has previous,
     * rewind, play/pause, forward and next actions plus the media style with the
     * session token, so the system shows the seekbar for it as well.
     */
    @OptIn(UnstableApi::class)
    private fun buildForegroundNotification(): Notification {
        val metadata = exoPlayer?.currentMediaItem?.mediaMetadata

        val builder = NotificationCompat.Builder(this, PLAYER_CHANNEL_NAME)
            .setSmallIcon(R.drawable.ic_launcher_lockscreen)
            .setContentTitle(metadata?.title ?: getString(R.string.app_name))
            .setContentText(metadata?.artist)
            .setContentIntent(
                PendingIntentCompat.getActivity(
                    this,
                    0,
                    buildNotificationIntent(),
                    PendingIntent.FLAG_UPDATE_CURRENT,
                    false
                )
            )
            .setDeleteIntent(
                buildForegroundActionPendingIntent(PlayerEvent.Stop, REQUEST_CODE_STOP)
            )
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setOngoing(true)
            .setShowWhen(false)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

        val isPlaying = runCatching { exoPlayer?.isPlaying == true }.getOrDefault(false)

        builder.addAction(
            R.drawable.ic_prev,
            getString(R.string.tooltip_previous),
            buildForegroundActionPendingIntent(PlayerEvent.Prev, REQUEST_CODE_PREV)
        )
        builder.addAction(
            R.drawable.ic_rewind,
            getString(R.string.rewind),
            buildForegroundActionPendingIntent(PlayerEvent.Rewind, REQUEST_CODE_REWIND)
        )
        builder.addAction(
            if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play,
            getString(if (isPlaying) R.string.pause else R.string.tooltip_play),
            buildForegroundActionPendingIntent(PlayerEvent.PlayPause, REQUEST_CODE_PLAY_PAUSE)
        )
        builder.addAction(
            R.drawable.ic_forward,
            getString(R.string.forward),
            buildForegroundActionPendingIntent(PlayerEvent.Forward, REQUEST_CODE_FORWARD)
        )
        builder.addAction(
            R.drawable.ic_next,
            getString(R.string.tooltip_next),
            buildForegroundActionPendingIntent(PlayerEvent.Next, REQUEST_CODE_NEXT)
        )

        // media style with the session so that the system renders it as a
        // proper media notification (compact actions + seekbar on Android 10+)
        mediaLibrarySession?.let { session ->
            builder.setStyle(
                MediaStyleNotificationHelper.MediaStyle(session)
                    .setShowActionsInCompactView(0, 2, 4)
            )
        }

        return builder.build()
    }

    private fun buildNotificationIntent(): Intent = Intent(this, getIntentActivity()).apply {
        putExtra(IntentData.maximizePlayer, true)
        putExtra(IntentData.offlinePlayer, isOfflinePlayer)
        putExtra(IntentData.audioOnly, isAudioOnlyPlayer)
        addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }

    private fun buildForegroundActionPendingIntent(event: PlayerEvent, requestCode: Int) =
        PendingIntentCompat.getBroadcast(
            this,
            requestCode,
            Intent(PRIME_PLAYER_ACTION)
                .setPackage(packageName)
                .putExtra(PlayerHelper.CONTROL_TYPE, event),
            PendingIntent.FLAG_UPDATE_CURRENT,
            false
        )

    private fun registerForegroundActionReceiver() {
        if (foregroundActionReceiver != null) return

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val event = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent?.getSerializableExtra(
                            PlayerHelper.CONTROL_TYPE,
                            PlayerEvent::class.java
                        )
                    } else {
                        @Suppress("DEPRECATION")
                        intent?.getSerializableExtra(PlayerHelper.CONTROL_TYPE) as? PlayerEvent
                    }
                }.getOrNull() ?: return

                handlePlayerAction(event)
            }
        }

        foregroundActionReceiver = receiver
        ContextCompat.registerReceiver(
            this,
            receiver,
            IntentFilter(PRIME_PLAYER_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    private fun unregisterForegroundActionReceiver() {
        runCatching {
            foregroundActionReceiver?.let { unregisterReceiver(it) }
        }
        foregroundActionReceiver = null
    }

    open fun getIntentActivity(): Class<*> = MainActivity::class.java

    abstract suspend fun onServiceCreated(args: Bundle)

    override fun onConnect(
        session: MediaSession,
        controller: MediaSession.ControllerInfo
    ): MediaSession.ConnectionResult {
        val connectionResult = super.onConnect(session, controller)

        val mediaNotificationSessionCommands =
            connectionResult.availableSessionCommands.buildUpon()
                .also { builder ->
                    builder.addSessionCommands(
                        listOf(
                            startServiceCommand,
                            runPlayerActionCommand,
                            stopServiceCommand
                        )
                    )
                }
                .build()

        val playerCommands = connectionResult.availablePlayerCommands.buildUpon()
            .add(Player.COMMAND_SEEK_TO_NEXT)
            .add(Player.COMMAND_SEEK_TO_PREVIOUS)
            .build()

        return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
            .setAvailableSessionCommands(mediaNotificationSessionCommands)
            .setAvailablePlayerCommands(playerCommands)
            .build()
    }

    @OptIn(UnstableApi::class)
    private fun createPlayerAndMediaSession() {
        val trackSelector = DefaultTrackSelectorWithAudioQualitySupport(
            this,
            PlayerHelper.primeAbrSelectionFactory
        )
        this.trackSelector = trackSelector

        val player = PlayerHelper.createPlayer(this, trackSelector)
        // prevent android from putting LibreTube to sleep when locked
        player.setWakeMode(if (isOfflinePlayer) C.WAKE_MODE_LOCAL else C.WAKE_MODE_NETWORK)
        player.addListener(playerListener)
        this.exoPlayer = player

        val forwardingPlayer = MediaSessionForwarder(player)

        // it's possible that this is called twice at the same time:
        // if the user rotates the screen while the initial media library session is still in creation
        // this results in a race condition which service is the first one to create a `MediaLibrarySession`
        // the other one will just crash
        try {
            mediaLibrarySession = MediaLibrarySession.Builder(this, forwardingPlayer, this)
                .setId(this.javaClass.name)
                .build()
        } catch (e: Exception) {
            Log.e(TAG(), "failed to start media library session because it already exists")
            e.printStackTrace()
            onDestroy()
        }
    }

    /**
     * Load the stream source and start the playback.
     *
     * This function should base its actions on the videoId variable.
     */
    @CallSuper
    open suspend fun startPlayback() {
        isTransitioning = true
    }

    private fun saveWatchPosition() {
        if (isTransitioning || !watchPositionsEnabled || !::videoId.isInitialized) return

        exoPlayer?.let { PlayerHelper.saveWatchPosition(it, videoId) }
    }

    override fun onMediaButtonEvent(
        session: MediaSession,
        controllerInfo: MediaSession.ControllerInfo,
        intent: Intent
    ): Boolean {
        val event: KeyEvent = intent.parcelableExtra(Intent.EXTRA_KEY_EVENT) ?: return false
        when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_NEXT -> {
                handlePlayerAction(PlayerEvent.Next)
                return true
            }

            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                handlePlayerAction(PlayerEvent.Prev)
                return true
            }

            KeyEvent.KEYCODE_MEDIA_REWIND -> {
                handlePlayerAction(PlayerEvent.Rewind)
            }

            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                handlePlayerAction(PlayerEvent.Forward)
            }

            KeyEvent.KEYCODE_MEDIA_STOP -> {
                handlePlayerAction(PlayerEvent.Stop)
            }
        }

        return super.onMediaButtonEvent(session, controllerInfo, intent)
    }

    /** PrimeTube: safely apply 0..15 dB LoudnessEnhancer gain on the active ExoPlayer audio session. */
    private fun applyVolumeBoost(boostDb: Int) {
        val clamped = boostDb.coerceIn(0, 15)
        val sessionId = exoPlayer?.audioSessionId ?: C.AUDIO_SESSION_ID_UNSET
        if (sessionId == C.AUDIO_SESSION_ID_UNSET || sessionId == 0) return
        runCatching {
            if (clamped == 0) {
                loudnessEnhancer?.enabled = false
                return
            }
            if (loudnessEnhancer == null || loudnessSessionId != sessionId) {
                loudnessEnhancer?.release()
                loudnessEnhancer = LoudnessEnhancer(sessionId)
                loudnessSessionId = sessionId
            }
            loudnessEnhancer?.setTargetGain(clamped * 100)
            loudnessEnhancer?.enabled = true
        }
    }

    override fun onDestroy() {
        // wait for a short time before killing the mediaSession
        // as the playerController must be released before we finish the session
        // otherwise there would be a
        // java.lang.SecurityException: Session rejected the connection request.
        // because there can't be two active playerControllers at the same time.
        handler.postDelayed(50) {
            saveWatchPosition()

            notificationProvider = null
            watchPositionTimer.destroy()

            unregisterForegroundActionReceiver()

            handler.removeCallbacksAndMessages(null)

            runCatching {
                loudnessEnhancer?.release()
                loudnessEnhancer = null
            }

            runCatching {
                exoPlayer?.stop()
                exoPlayer?.release()
            }

            // PrimeTube: drop the released player + selector and cancel any
            // subclass recovery scope, so a delayed watchdog / onError recovery
            // coroutine can no longer call startPlayback() on the RELEASED player
            exoPlayer = null
            trackSelector = null
            cleanupRecovery()

            kotlin.runCatching {
                mediaLibrarySession?.release()
                mediaLibrarySession = null
            }

            PlayingQueue.clear()

            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()

            super.onDestroy()
        }
    }

    /**
     * Stop the service when app is removed from the task manager.
     */
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        onDestroy()
    }

    /**
     * [Player] wrapper that handles seeking actions (next/previous) itself instead of using the
     * default [Player] implementation
     */
    inner class MediaSessionForwarder(player: Player) : ForwardingPlayer(player) {
        override fun hasNextMediaItem(): Boolean {
            return PlayingQueue.hasNext()
        }

        override fun hasPreviousMediaItem(): Boolean {
            return PlayingQueue.hasPrev()
        }

        override fun seekToPrevious() {
            handlePlayerAction(PlayerEvent.Prev)
        }

        override fun seekToNext() {
            handlePlayerAction(PlayerEvent.Next)
        }

        override fun getAvailableCommands(): Player.Commands {
            return super.getAvailableCommands().buildUpon()
                .addAll(COMMAND_SEEK_TO_PREVIOUS, COMMAND_SEEK_TO_NEXT)
                .build()
        }

        override fun isCommandAvailable(command: Int): Boolean {
            if (command == COMMAND_SEEK_TO_NEXT || command == COMMAND_SEEK_TO_PREVIOUS) return true

            return super.isCommandAvailable(command)
        }
    }

    companion object {
        private const val START_SERVICE_ACTION = "start_service_action"
        private const val STOP_SERVICE_ACTION = "stop_service_action"
        private const val RUN_PLAYER_COMMAND_ACTION = "run_player_command_action"

        // PrimeTube: PiP remote actions (system PiP menu buttons)
        const val PRIME_PIP_PLAY_PAUSE = "com.github.libretube.action.PRIME_PIP_PLAY_PAUSE"
        const val PRIME_PIP_NEXT = "com.github.libretube.action.PRIME_PIP_NEXT"
        const val PRIME_PIP_PREV = "com.github.libretube.action.PRIME_PIP_PREV"

        private const val PRIME_PLAYER_ACTION =
            "com.github.libretube.services.AbstractPlayerService.FOREGROUND_ACTION"

        private const val REQUEST_CODE_PREV = 101
        private const val REQUEST_CODE_REWIND = 102
        private const val REQUEST_CODE_PLAY_PAUSE = 103
        private const val REQUEST_CODE_FORWARD = 104
        private const val REQUEST_CODE_NEXT = 105
        private const val REQUEST_CODE_STOP = 106

        val startServiceCommand = SessionCommand(START_SERVICE_ACTION, Bundle.EMPTY)
        val stopServiceCommand = SessionCommand(STOP_SERVICE_ACTION, Bundle.EMPTY)
        val runPlayerActionCommand = SessionCommand(RUN_PLAYER_COMMAND_ACTION, Bundle.EMPTY)
    }
}
