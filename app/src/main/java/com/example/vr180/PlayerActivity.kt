package com.example.vr180

import android.hardware.input.InputManager
import android.media.AudioManager
import android.net.Uri
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.annotation.StringRes
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import com.example.vr180.data.ProfileStore
import com.example.vr180.data.SceneRepository
import com.example.vr180.input.ControllerChoice
import com.example.vr180.input.ControllerInput
import com.example.vr180.input.VrAction
import com.example.vr180.model.LensProfile
import com.example.vr180.model.SceneCalib
import com.example.vr180.model.VideoLayout
import com.example.vr180.model.displayName
import com.example.vr180.model.labelRes
import com.example.vr180.player.HardwareOnly
import com.example.vr180.player.Playlist
import com.example.vr180.player.VideoTypeDetector
import com.example.vr180.player.VideoTypeHost
import com.example.vr180.player.fmtTime
import com.example.vr180.player.seekStepMs
import com.example.vr180.player.stepsFor
import com.example.vr180.render.M3
import com.example.vr180.render.VrRenderer
import com.example.vr180.smb.LocalNetworkPermission
import com.example.vr180.smb.SmbRepository
import com.example.vr180.player.RoutingDataSource
import com.example.vr180.source.ORIGINAL_LABEL
import com.example.vr180.source.SidecarIo
import com.example.vr180.source.SidecarRef
import com.example.vr180.tracking.HeadTracker
import com.example.vr180.ui.friendlyErrorRes
import com.example.vr180.vrui.CalibrationHost
import com.example.vr180.vrui.CalibrationPages
import com.example.vr180.vrui.Icon
import com.example.vr180.vrui.MenuItem
import com.example.vr180.vrui.MenuPage
import com.example.vr180.vrui.NavAction
import com.example.vr180.vrui.PageStyle
import com.example.vr180.vrui.VrMenu
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * VR player. Thread roles:
 *   Main thread: ExoPlayer, input events, Activity lifecycle
 *   GL thread: rendering, VR menu (all menu state is changed only here)
 *   io: SMB reads/writes and settings file access
 */
class PlayerActivity : ComponentActivity() {

    companion object {
        const val EXTRA_URIS = "uris"           // versions, sorted from high to low
        const val EXTRA_LABELS = "labels"
        const val EXTRA_SIDECAR = "sidecar"     // scene calibration file location (SidecarRef.encode())
        const val EXTRA_TITLE = "title"
        const val EXTRA_PLAYLIST_INDEX = "playlistIndex"    // position in Playlist.items, -1 = no playlist
        private const val SEEK_HOLD_INTERVAL_MS = 300L
    }

    private lateinit var store: ProfileStore
    private lateinit var tracker: HeadTracker
    private lateinit var renderer: VrRenderer
    private lateinit var glView: GLSurfaceView
    private lateinit var input: ControllerInput
    private var controllerChoice = ControllerChoice.AUTO
    private val menu = VrMenu()
    private val io = Executors.newSingleThreadExecutor()
    @Volatile private var playlistIndex = -1

    private var player: ExoPlayer? = null
    private lateinit var trackSelector: DefaultTrackSelector
    private var videoSurface: Surface? = null

    @Volatile private var uris = listOf<String>()
    private var labels = listOf<String>()
    @Volatile private var sidecar: SidecarRef? = null
    private lateinit var sidecarIo: SidecarIo
    private lateinit var scenes: SceneRepository
    private lateinit var videoType: VideoTypeDetector   // set after onCreate builds the renderer
    @Volatile private var videoTitle = ""     // written on the main thread (when switching videos), read on the GL thread when drawing the title
    private var variantIndex = 0
    private var failedVariant = -1

    // Status text (written on the main thread, read on the GL thread)
    @Volatile private var playing = false
    @Volatile private var decoderName = "—"
    @Volatile private var videoSize = "—"
    @Volatile private var controllerName = ""
    @Volatile private var message = ""
    @Volatile private var playerFailed = false      // playback error: the menu's play button becomes "Retry"
    @Volatile private var playerEnded = false       // finished: the play button becomes "Replay"
    @Volatile private var buffering = false
    @Volatile private var posMs = 0L
    @Volatile private var durMs = 0L
    @Volatile private var sceneLoaded = false
    @Volatile private var sidecarUnread = false     // the calibration file next to the video could not be read, so it must not be overwritten
    @Volatile private var started = false           // before the user presses start with the glasses on, do not play and do not recenter

    private val ui = Handler(Looper.getMainLooper())
    private var deviceListener: InputManager.InputDeviceListener? = null
    private val clock = object : Runnable {
        override fun run() {
            player?.let { p ->
                val pos = p.currentPosition
                val dur = p.duration.coerceAtLeast(0L)
                if (pos / 1000 != posMs / 1000 || dur != durMs) {
                    posMs = pos; durMs = dur
                    // Time is shown only on the main control bar's progress bar; re-uploading the whole page every second on other pages is wasteful (it can drop frames during calibration)
                    if (::glView.isInitialized) glView.queueEvent { if (menu.page === mainPage) menu.invalidate() }
                }
            }
            ui.postDelayed(this, 500)
        }
    }

    // Below: accessed on the GL thread only
    private var lastHead = M3.identity()
    private var replaceMenu = false

    private val calib = CalibrationPages(this, object : CalibrationHost {
        override val renderer: VrRenderer get() = this@PlayerActivity.renderer
        override val menu: VrMenu get() = this@PlayerActivity.menu
        override val lastHead: FloatArray get() = this@PlayerActivity.lastHead
        override fun editScene(edit: () -> Unit) = this@PlayerActivity.editScene(edit)
        override fun postMessage(text: String) = this@PlayerActivity.postMessage(text)
        override fun saveScene(s: SceneCalib) = this@PlayerActivity.saveScene(s)
        override fun saveLens(l: LensProfile) {
            io.execute {
                postMessage(
                    if (store.upsertActive(l)) getString(R.string.player_lens_saved, l.displayName(this@PlayerActivity))
                    else getString(R.string.player_save_failed)
                )
            }
        }
        override fun backToMain() = this@PlayerActivity.backToMain()
    })

    // ------------------------------------------------------------------ Lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = ProfileStore.get(this)
        // The intent names the video opened first; the saved state names the one playing when the system closed the player
        val video = savedInstanceState?.takeIf { it.containsKey(EXTRA_URIS) } ?: intent.extras ?: Bundle.EMPTY
        uris = video.getStringArrayList(EXTRA_URIS).orEmpty()
        labels = video.getStringArrayList(EXTRA_LABELS).orEmpty()
        sidecar = SidecarRef.decode(video.getString(EXTRA_SIDECAR))
        sidecarIo = SidecarIo(this)
        scenes = SceneRepository(store, sidecarIo)
        videoTitle = video.getString(EXTRA_TITLE).orEmpty()
        if (uris.isEmpty()) { finish(); return }
        // After process death the Playlist is empty or was replaced by another list: if it does not match, treat it as no playlist
        playlistIndex = video.getInt(EXTRA_PLAYLIST_INDEX, -1)
            .takeIf { Playlist.items.getOrNull(it)?.uris == uris } ?: -1

        val device = store.loadDevice()
        tracker = HeadTracker(this, display?.rotation ?: Surface.ROTATION_90).apply {
            predictionMs = device.predictionMs
            yawDriftDegPerSec = device.yawDriftDegPerSec
            fullRecenter = device.fullRecenter
        }
        renderer = VrRenderer(tracker) { s ->
            // GL thread: after the GL context is rebuilt the menu texture is replaced with a 1x1 transparent one, so redraw once; otherwise an open menu stays invisible
            menu.invalidate()
            runOnUiThread { videoSurface = s; player?.setVideoSurface(s) }
        }.apply {
            lens = store.loadLenses().active
            pxPerMm = if (device.pxPerMm > 0f) device.pxPerMm else systemPxPerMm()
            uiF = menu.f; uiR = menu.r; uiU = menu.u; uiHalf = menu.half
            frameHook = { head -> onGlFrame(head) }
        }
        videoType = VideoTypeDetector(store, io, renderer, object : VideoTypeHost {
            override val videoTitle: String get() = this@PlayerActivity.videoTitle
            // The phone's copy alone does not tell which type is set for this video
            override val sceneLoaded: Boolean get() = this@PlayerActivity.sceneLoaded && !sidecarUnread
            override val sceneKey: String get() = this@PlayerActivity.sceneKey
            override fun refreshStatus() = this@PlayerActivity.refreshStatus()
        })
        videoType.autoFromName()

        glView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            preserveEGLContextOnPause = true
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        setContentView(glView)
        goImmersive()

        // Cardboard button = screen touch: a short tap selects, a long press recenters
        val gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean { dispatch(VrAction.SELECT, fromTap = true); return true }
            override fun onLongPress(e: MotionEvent) { dispatch(VrAction.RECENTER) }
        })
        glView.setOnTouchListener { _, ev -> gestures.onTouchEvent(ev); true }

        controllerChoice = store.loadControllerChoice()
        input = ControllerInput({ controllerChoice }) { a, held -> dispatch(a, heldMs = held) }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = dispatch(VrAction.BACK)
        })
        watchControllers()

        if (!tracker.available) {
            message = getString(R.string.player_no_head_tracking)
        }
        // After the system reclaims the process and returns directly to the player, SmbRepository is empty; without setting it, this would be treated as "can't reach the NAS"
        // With several connections, find the matching one by the video URL's host and share folder; reuse the one the browse screen already connected.
        smbUri()?.takeUnless { SmbRepository.isConfiguredFor(it.host, it.pathSegments.firstOrNull()) }?.let { u ->
            store.loadSmbProfiles()
                .firstOrNull { it.conn.host == u.host && it.conn.share == u.pathSegments.firstOrNull() }
                ?.let { SmbRepository.configure(it.conn) }
        }
        nasSetupProblem()?.let { message = getString(it) }
        loadScene()
        createPlayer()
        playVariant(0)
        resumeSavedPosition()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArrayList(EXTRA_URIS, ArrayList(uris))
        outState.putStringArrayList(EXTRA_LABELS, ArrayList(labels))
        outState.putString(EXTRA_SIDECAR, sidecar?.encode())
        outState.putString(EXTRA_TITLE, videoTitle)
        outState.putInt(EXTRA_PLAYLIST_INDEX, playlistIndex)
    }

    private fun smbUri(): Uri? = uris.firstOrNull { it.startsWith("smb:") }?.let(Uri::parse)

    /**
     * Why this phone cannot read the NAS whatever the network does, or null. Shown instead of "can't reach the NAS":
     * the permission is missing, or the connection was changed or deleted since the list was opened.
     */
    @StringRes
    private fun nasSetupProblem(): Int? {
        val u = smbUri() ?: return null
        return when {
            !LocalNetworkPermission.granted(this) -> R.string.player_no_local_network_permission
            !SmbRepository.isConfiguredFor(u.host, u.pathSegments.firstOrNull()) -> R.string.player_nas_connection_missing
            else -> null
        }
    }

    override fun onResume() {
        super.onResume()
        tracker.start()   // Before the GL thread resumes, so its first frame already leaves the paused time out of drift
        glView.onResume()
        goImmersive()
        ui.post(clock)
    }

    override fun onPause() {
        super.onPause()
        input.cancel()
        ui.removeCallbacks(clock)
        tracker.stop()
        glView.onPause()
        saveCurrentPosition()
        player?.pause()
        // onDestroy can come seconds later, after the next player has asked for the hardware decoder.
        // Last here: the GL thread is stopped and the position has been read
        if (isFinishing) { player?.release(); player = null }
    }

    override fun onDestroy() {
        super.onDestroy()
        ui.removeCallbacks(clock)
        deviceListener?.let { (getSystemService(INPUT_SERVICE) as InputManager).unregisterInputDeviceListener(it) }
        player?.release(); player = null
        if (::renderer.isInitialized) renderer.release()
        io.shutdown()
    }

    // ------------------------------------------------------------------ Input

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean =
        input.onKeyDown(keyCode, event) || super.onKeyDown(keyCode, event)

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean =
        input.onKeyUp(keyCode, event) || super.onKeyUp(keyCode, event)

    override fun onGenericMotionEvent(event: MotionEvent): Boolean =
        input.onGenericMotion(event) || super.onGenericMotionEvent(event)

    private fun dispatch(a: VrAction, fromTap: Boolean = false, heldMs: Long = 0L) {
        if (!started) {
            if (heldMs == 0L) glView.queueEvent { if (a == VrAction.BACK) runOnUiThread { finish() } else startPlayback() }
            return
        }
        when (a) {
            VrAction.PLAY_PAUSE -> playButton()
            VrAction.VOL_UP -> adjustVolume(AudioManager.ADJUST_RAISE)
            VrAction.VOL_DOWN -> adjustVolume(AudioManager.ADJUST_LOWER)
            else -> glView.queueEvent { handleOnGl(a, fromTap, heldMs) }
        }
    }

    /** GL thread. */
    private fun handleOnGl(a: VrAction, fromTap: Boolean, heldMs: Long) {
        when (a) {
            // During lens calibration the rewind/fast-forward keys switch the test pattern (also when the panel is hidden); otherwise they skip 10 seconds
            VrAction.SEEK_BACK, VrAction.SEEK_FWD -> {
                val d = if (a == VrAction.SEEK_FWD) 1 else -1
                if (menu.page === calib.lensPage) cyclePattern(d) else runOnUiThread { seekBy(d * 10_000L) }
            }
            VrAction.TRIGGER -> when {
                menu.concealed -> showMenu()
                menu.visible || calib.aiming -> handleOnGl(VrAction.SELECT, fromTap, heldMs)
                else -> runOnUiThread { playButton() }
            }
            VrAction.RECENTER -> { tracker.recenter(); replaceMenu = menu.visible }
            // On the calibration page, the menu key only hides the panel and keeps the changes; pressing it again returns to the same page. Discarding changes is only done with B or "Cancel"
            VrAction.MENU -> when {
                menu.concealed -> showMenu()
                menu.visible && calib.isCalibPage(menu.page) -> {
                    if (calib.aiming) { calib.aiming = false; menu.open(calib.scenePage) }
                    menu.conceal()
                }
                menu.visible -> closeMenu()
                else -> showMenu()
            }
            else -> {
                if (menu.concealed && (a == VrAction.SELECT || a == VrAction.BACK)) {
                    showMenu()
                } else if (calib.aiming && a == VrAction.SELECT && !(fromTap && menu.isGazingAtItem())) {
                    calib.captureFront()
                } else if (!menu.visible) {
                    when (a) {
                        VrAction.SELECT, VrAction.BACK -> showMenu()
                        // Lens calibration panel hidden: the screen shows the test pattern, so left/right switch the pattern (one-handed setup has no rewind/fast-forward keys)
                        VrAction.LEFT, VrAction.RIGHT -> if (menu.concealed && menu.page === calib.lensPage) {
                            if (heldMs == 0L) cyclePattern(if (a == VrAction.LEFT) -1 else 1)
                        } else {
                            holdSeek(if (a == VrAction.LEFT) -1 else 1, heldMs)
                        }
                        // Up/down: previous/next video. Holding does not repeat; while the calibration panel is hidden it does not switch, so edits are not lost with the video
                        VrAction.UP, VrAction.DOWN -> if (heldMs == 0L && !menu.concealed) {
                            runOnUiThread { switchVideo(if (a == VrAction.UP) -1 else 1) }
                        }
                        else -> {}
                    }
                } else if (fromTap && !menu.isGazingAtItem()) {
                    // Looking away and pressing the Cardboard button closes the menu on the main menu; ignored on calibration pages to avoid accidentally hitting "Reset" and similar buttons
                    if (menu.page === mainPage) closeMenu()
                } else {
                    val nav = a.toNav() ?: return
                    val horizontal = a == VrAction.LEFT || a == VrAction.RIGHT
                    // The progress bar's left/right uses the same function as when the menu is closed, so hold speed and step size are identical
                    if (horizontal && menu.focusedIsSeek()) {
                        holdSeek(if (a == VrAction.LEFT) -1 else 1, heldMs)
                        return
                    }
                    // Holding left/right on a value item accelerates: the longer you hold, the bigger the step; during calibration you do not have to adjust one step at a time
                    val times = if ((a == VrAction.LEFT || a == VrAction.RIGHT) && menu.focusedIsStepper())
                        stepsFor(heldMs) else 1
                    repeat(times) { menu.handle(nav) }
                }
            }
        }
    }

    private fun showMenuIfHidden() {
        if (!menu.visible) showMenu()
    }

    /** GL thread: open the menu. If a calibration page was hidden, return to that page; otherwise open the main menu. */
    private fun showMenu() {
        if (menu.concealed) menu.reveal(lastHead, CalibrationPages.CALIB_PANEL_PITCH)
        else menu.show(mainPage, lastHead)
    }

    private val patterns = listOf(VrRenderer.Mode.CENTER, VrRenderer.Mode.NONIUS, VrRenderer.Mode.GRID)

    /** GL thread: switch the lens calibration test pattern forward or back by one. */
    private fun cyclePattern(d: Int) {
        val i = patterns.indexOf(renderer.mode).coerceAtLeast(0)
        renderer.mode = patterns[(i + d + patterns.size) % patterns.size]
        menu.invalidate()
    }

    private var lastHeldSeekMs = 0L

    /** Pressing starts a jump immediately; while held, jump at most once per SEEK_HOLD_INTERVAL_MS. */
    private fun seekAllowed(heldMs: Long): Boolean {
        if (heldMs == 0L) { lastHeldSeekMs = 0L; return true }
        if (heldMs - lastHeldSeekMs < SEEK_HOLD_INTERVAL_MS) return false
        lastHeldSeekMs = heldMs
        return true
    }

    /**
     * GL thread: rewind/fast-forward or left/right pressed and held. While held, jumps at most once per SEEK_HOLD_INTERVAL_MS,
     * step size grows with hold time (seekStepMs); during a hold it is computed from the last target (see seekBy).
     */
    private fun holdSeek(dir: Int, heldMs: Long) {
        if (!seekAllowed(heldMs)) return
        val ms = seekStepMs(heldMs) * dir
        val continuing = heldMs > 0L
        runOnUiThread { seekBy(ms, continuing) }
    }

    private fun VrAction.toNav(): NavAction? = when (this) {
        VrAction.UP -> NavAction.UP
        VrAction.DOWN -> NavAction.DOWN
        VrAction.LEFT -> NavAction.LEFT
        VrAction.RIGHT -> NavAction.RIGHT
        VrAction.SELECT -> NavAction.SELECT
        VrAction.BACK -> NavAction.BACK
        else -> null
    }

    /** GL thread: called every frame by the renderer. */
    private fun onGlFrame(head: FloatArray) {
        lastHead = head
        if (!started) {
            // Not started yet: the hint panel follows the gaze so it is always visible when the glasses are on
            if (menu.page !== startPage) menu.show(startPage, head)
            menu.placeInFront(head)
        }
        if (replaceMenu) {
            replaceMenu = false
            menu.placeInFront(head, if (calib.isCalibPage(menu.page)) CalibrationPages.CALIB_PANEL_PITCH else null)
        }
        if (menu.onFrame(head)) renderer.uploadUi(menu.bitmap)
        renderer.uiOn = menu.visible
    }

    private fun watchControllers() {
        val im = getSystemService(INPUT_SERVICE) as InputManager
        fun refresh() {
            val names = im.inputDeviceIds.asList().mapNotNull { im.getInputDevice(it) }
                .filter { d ->
                    d.isExternal && (d.supportsSource(InputDevice.SOURCE_GAMEPAD) ||
                        d.supportsSource(InputDevice.SOURCE_JOYSTICK) ||
                        d.supportsSource(InputDevice.SOURCE_DPAD) ||
                        d.supportsSource(InputDevice.SOURCE_KEYBOARD))
                }
                .map { getString(R.string.player_controller_device, it.name, getString(controllerChoice.resolve(it.name).labelRes)) }.distinct()
            controllerName = if (names.isEmpty()) getString(R.string.player_not_connected)
                else names.joinToString(getString(R.string.player_list_separator))
            refreshStatus()
        }
        val l = object : InputManager.InputDeviceListener {
            override fun onInputDeviceAdded(id: Int) = refresh()
            // A controller that drops out mid-hold never sends key-up or a centered stick, so stop the repeat here.
            // Main thread (registered with a null Handler from onCreate), the same thread ControllerInput runs on.
            override fun onInputDeviceRemoved(id: Int) { input.cancel(); refresh() }
            override fun onInputDeviceChanged(id: Int) = refresh()
        }
        deviceListener = l
        im.registerInputDeviceListener(l, null)
        refresh()
    }

    // ------------------------------------------------------------------ Playback

    private fun createPlayer() {
        val renderers = DefaultRenderersFactory(this)
            .setMediaCodecSelector(HardwareOnly.codecSelector)
            // If initialization fails, try the lower-priority decoder. The list comes from the selector above and contains only hardware decoders, so it does not fall back to software
            .setEnableDecoderFallback(true)
        trackSelector = DefaultTrackSelector(this)
        val loadControl = DefaultLoadControl.Builder()
            // After start/seek, buffer 1 second before playing (Media3 default); after a mid-playback stall, buffer 5 seconds to avoid repeated stutter
            .setBufferDurationsMs(15_000, 40_000, 1_000, 5_000)
            .build()

        val p = ExoPlayer.Builder(this, renderers)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            // Pause for calls and other players, and when headphones disconnect
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setMediaSourceFactory(ProgressiveMediaSource.Factory(RoutingDataSource.Factory(this)))
            .build()
        // The keyframe interval of 8K HEVC is often several seconds: an exact seek must decode from the previous keyframe to the target, so while holding a continuous skip almost no picture is shown.
        // A seek to the nearest keyframe is much faster; an error of a second or two does not matter for watching
        p.setSeekParameters(SeekParameters.CLOSEST_SYNC)

        p.addListener(object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                videoType.onTracksChanged(tracks)
                if (!tracks.containsType(C.TRACK_TYPE_VIDEO) ||
                    tracks.isTypeSupported(C.TRACK_TYPE_VIDEO, /* allowExceedsCapabilities = */ false)
                ) return
                // Trying anyway only makes sense when some decoder handles the codec; without one, only the sound would play
                val hasDecoder = tracks.isTypeSupported(C.TRACK_TYPE_VIDEO, /* allowExceedsCapabilities = */ true)
                if (isLastVariant() && hasDecoder) {
                    message = getString(R.string.player_exceeds_decoder)
                    refreshStatus()
                } else {
                    fallback(getString(R.string.player_decoder_unsupported))
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                when (error.errorCode) {
                    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                    PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
                        fallback(error.errorCodeName)
                    // It was decoding until now (heat, codec reset): the last version can be played again, so do not ask to convert it
                    PlaybackException.ERROR_CODE_DECODING_FAILED -> fallback(error.errorCodeName, R.string.player_decoder_stopped)
                    else -> {
                        playerFailed = true
                        message = nasSetupProblem()?.let { getString(it) } ?: playbackErrorText(error)
                        refreshStatus()
                        glView.queueEvent { showMenuIfHidden() }
                    }
                }
            }

            // Not isPlaying: while buffering the button must read Pause, so the user can stop before playback resumes
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                playing = playWhenReady; refreshStatus()
            }

            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                playerEnded = state == Player.STATE_ENDED
                if (state == Player.STATE_READY) playerFailed = false
                refreshStatus()
                if (playerEnded) {
                    saveCurrentPosition()   // finished: the saved position is cleared, so next time it starts from the beginning
                    glView.queueEvent { showMenuIfHidden() }
                }
            }

            override fun onVideoSizeChanged(size: VideoSize) {
                if (size.width > 0) {
                    videoSize = "${size.width}×${size.height}"
                    renderer.videoAspect = size.width * size.pixelWidthHeightRatio / size.height
                    refreshStatus()
                }
            }

            override fun onRenderedFirstFrame() {
                renderer.holdVideoFrame = false
                renderer.dimVideo = false
                renderer.hasVideo = true
            }
        })
        p.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                this@PlayerActivity.decoderName = decoderName
                refreshStatus()
            }
        })
        videoSurface?.let(p::setVideoSurface)
        player = p
    }

    /** keepFrame: when switching videos or downgrading the version, keep the previous frame until the new first frame arrives, instead of going black first (avoids a flicker). */
    private fun playVariant(i: Int, keepFrame: Boolean = false) {
        val p = player ?: return
        variantIndex = i
        // Decoders often report a limit more conservative than their real capability (e.g. report 8K30 but can actually decode 8K60).
        // If a lower version exists, downgrade as declared; if this is already the last version, still try, and if it truly cannot decode, onPlayerError handles it.
        trackSelector.setParameters(
            trackSelector.buildUponParameters().setExceedRendererCapabilitiesIfNecessary(isLastVariant()).build()
        )
        if (keepFrame) { renderer.holdVideoFrame = true; renderer.dimVideo = true }
        else { renderer.hasVideo = false; renderer.holdVideoFrame = false; renderer.dimVideo = false }
        seekTarget = -1L
        decoderName = "—"; videoSize = "—"
        p.setMediaItem(MediaItem.fromUri(uris[i]))
        p.prepare()
        p.playWhenReady = started
        refreshStatus()
    }

    private fun isLastVariant() = variantIndex == uris.lastIndex

    /** If the current version cannot be hardware decoded, automatically play the next lower-resolution version; without one, show [lastMessage]. */
    private fun fallback(reason: String, @StringRes lastMessage: Int = R.string.player_no_variant_decodable) {
        if (failedVariant == variantIndex) return
        failedVariant = variantIndex
        if (variantIndex + 1 < uris.size) {
            val label = labels.getOrNull(variantIndex)?.let { variantLabel(it) } ?: getString(R.string.player_this_variant)
            message = getString(R.string.player_fallback_variant, label, reason)
            // If it fails midway (overheating, transient error), resume from the same position rather than the start
            val pos = player?.currentPosition ?: 0L
            playVariant(variantIndex + 1, keepFrame = true)
            if (pos > 0) seekTo(pos)
        } else {
            message = getString(lastMessage, reason)
            playerFailed = true
            player?.stop()
            refreshStatus()
            glView.queueEvent { showMenuIfHidden() }
        }
    }

    /** Main menu play button: play/pause, retry, or replay depending on state. */
    private fun playButton() {
        val p = player ?: return
        when {
            playerFailed -> {
                val pos = p.currentPosition
                playerFailed = false; failedVariant = -1; message = ""
                // The NAS may be back: get this video's calibration too, unless it is being edited right now
                if (sidecarUnread) glView.queueEvent { if (!calib.isCalibPage(menu.page)) reloadScene() }
                playVariant(variantIndex)
                if (pos > 0) seekTo(pos)
            }
            playerEnded -> { seekTo(0); p.play() }
            else -> togglePlay()
        }
    }

    private fun playbackErrorText(e: PlaybackException): String {
        val reason = when (e.errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED -> getString(R.string.player_error_network)
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> getString(R.string.player_error_timeout)
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> getString(R.string.player_error_not_found)
            PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> getString(R.string.player_error_no_permission)
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> getString(R.string.player_error_bad_file)
            // Login refused, share not found…: the code does not say, the exception does
            else -> e.cause?.let { friendlyErrorRes(it) }?.let { getString(it) } ?: getString(R.string.player_error_generic, e.errorCodeName)
        }
        return getString(R.string.player_error_retry_hint, reason)
    }

    /** Main thread: switch to the previous (-1) or next (+1) video in the playlist. */
    private fun switchVideo(d: Int) {
        val items = Playlist.items
        val i = playlistIndex + d
        if (playlistIndex < 0 || i !in items.indices) {
            message = when {
                playlistIndex < 0 -> getString(R.string.player_no_playlist)
                d > 0 -> getString(R.string.player_last_video)
                else -> getString(R.string.player_first_video)
            }
            refreshStatus()
            return
        }
        val item = items[i]
        saveCurrentPosition()
        playlistIndex = i
        uris = item.uris
        labels = item.labels
        sidecar = SidecarRef.decode(item.sidecar)
        videoTitle = item.title
        videoType.autoFromName()
        failedVariant = -1; playerFailed = false; playerEnded = false; message = ""
        sceneLoaded = false; sidecarUnread = false
        loadScene()
        playVariant(0, keepFrame = true)
        resumeSavedPosition()
    }

    /**
     * Main thread: remember where this video was watched up to (not saved before playback has started, so the existing record is not overwritten).
     * After an error the player still reports the position it failed at (or was going to resume from), so that is saved too.
     */
    private fun saveCurrentPosition() {
        val p = player ?: return
        if (!started) return
        val key = sceneKey
        val pos = p.currentPosition
        val dur = p.duration.takeIf { it > 0 } ?: -1L
        io.execute { store.savePosition(key, pos, dur) }
    }

    /** Main thread: when a video starts playing, resume from the saved position if one exists. */
    private fun resumeSavedPosition() {
        val pos = store.loadPosition(sceneKey) ?: return
        // A warning from startup (no head tracking, no NAS access) matters more
        if (message.isBlank()) message = getString(R.string.player_resuming_at, fmtTime(pos))
        seekTo(pos)
    }

    /** Main thread: adjust media volume. The system volume panel is not visible in VR, so it is not shown; the change is written to the menu status line. */
    private fun adjustVolume(direction: Int) {
        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0)
        message = getString(
            R.string.player_volume,
            am.getStreamVolume(AudioManager.STREAM_MUSIC),
            am.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
        )
        refreshStatus()
    }

    private fun togglePlay() {
        val p = player ?: return
        if (p.playWhenReady) p.pause() else p.play()
    }

    /** Main thread: the target position of the last seek, used while holding to skip continuously. */
    private var seekTarget = -1L

    /**
     * Main thread: relative seek. The player seeks to the nearest keyframe (CLOSEST_SYNC), so the position may be off by a second or two;
     * when continuing (holding to skip), it is computed from the last target, so it does not get stuck at the same position due to keyframe alignment.
     */
    private fun seekBy(ms: Long, continuing: Boolean = false) {
        val p = player ?: return
        val base = if (continuing && seekTarget >= 0) seekTarget else p.currentPosition
        var target = (base + ms).coerceAtLeast(0L)
        if (p.duration > 0) target = target.coerceAtMost(p.duration)
        seekTo(target)
    }

    /** Main thread: absolute seek. Every seek goes through here so [seekTarget] stays in step with the player. */
    private fun seekTo(target: Long) {
        player?.seekTo(target)
        seekTarget = target
        // The progress bar and time update to the new position immediately, without waiting for the clock that ticks every 500 ms
        posMs = target
        refreshStatus()
    }

    /** Any thread: show a message in the status line. */
    private fun postMessage(text: String) {
        message = text
        runOnUiThread { refreshStatus() }
    }

    /** Main thread. The screen stays on while watching (also paused), but not after the end or an error, when nobody may be looking. */
    private fun updateKeepScreenOn() {
        if (playerEnded || playerFailed) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /** Main thread. */
    private fun refreshStatus() {
        updateKeepScreenOn()
        val label = variantLabel(labels.getOrElse(variantIndex) { "" })
        // Most important first: the control bar status shows at most 2 lines, and the rest is cut off
        menu.status = buildString {
            if (message.isNotBlank()) append(message).append('\n')
            // Time is shown on the control bar's progress bar, so it is not repeated here
            val parts = ArrayList<String>()
            if (buffering) parts += getString(R.string.player_status_loading)
            if (sidecarUnread) parts += getString(R.string.player_status_scene_unread)
            if (label.isNotBlank()) parts += getString(R.string.player_status_variant, label, variantIndex + 1, uris.size)
            parts += videoSize
            parts += getString(R.string.player_status_decoder, decoderName)
            parts += getString(R.string.player_status_controller, controllerName)
            if (::renderer.isInitialized && renderer.scene.isCalibrated) parts += getString(R.string.player_status_scene_applied)
            if (::renderer.isInitialized) {
                val eff = renderer.scene.layout.effective(renderer.autoLayout)
                if (eff != VideoLayout.VR180) parts += layoutLabel(eff)
            }
            append(parts.filter { it.isNotBlank() }.joinToString(" · "))
        }
        if (::glView.isInitialized) glView.queueEvent { menu.invalidate() }
    }

    // ------------------------------------------------------------------ Scene calibration access

    private val sceneKey get() = sidecar?.key ?: uris.first()

    /** Main thread. The position is taken when queued: if the NAS is slow and the video changes before reading finishes, the old video's calibration is not applied to the new one. [then] runs on the io thread after a finished read. */
    private fun loadScene(then: () -> Unit = {}) {
        val key = sceneKey
        val sc = sidecar
        io.execute {
            if (key != sceneKey) return@execute   // Already skipped past: do not make the current video wait for this read
            val loaded = scenes.load(key, sc)
            if (key != sceneKey) return@execute
            renderer.scene = loaded.scene ?: SceneCalib()
            sidecarUnread = loaded.sidecarUnread
            sceneLoaded = true
            videoType.rememberAutoTypeNow()
            if (message == getString(R.string.player_scene_loading)) message = ""
            runOnUiThread { refreshStatus() }
            then()
        }
    }

    /** GL thread: read the calibration again after a failed read. Edits wait until it is done (sceneLoaded). */
    private fun reloadScene(then: () -> Unit = {}) {
        sceneLoaded = false
        runOnUiThread { loadScene(then) }
    }

    /**
     * GL thread, from the settings page: runs [edit] once this video's calibration is known.
     * After a failed read it reads again first, because saving an edit made without seeing the file next to the video would overwrite it.
     * If that fails too, the edit starts from the phone's copy and saveScene leaves the file alone.
     */
    private fun editScene(edit: () -> Unit) {
        if (sceneLoaded && !sidecarUnread) { edit(); return }
        postMessage(getString(R.string.player_scene_loading))
        if (!sceneLoaded) return
        val key = sceneKey
        reloadScene {
            glView.queueEvent { if (key == sceneKey && menu.visible && menu.page === settingsPage) edit() }
        }
    }

    /** The position is taken when queued: if the video changes before saving, it is saved to the original video. */
    private fun saveScene(s: SceneCalib) {
        val key = sceneKey
        val sc = sidecar
        val unread = sidecarUnread
        io.execute {
            message = getString(when (scenes.save(key, sc, s, unread)) {
                SceneRepository.Saved.PHONE -> R.string.player_scene_saved_phone
                SceneRepository.Saved.BOTH -> R.string.player_scene_saved_both
                SceneRepository.Saved.PHONE_ONLY -> R.string.player_scene_saved_phone_only
                SceneRepository.Saved.FAILED -> R.string.player_save_failed
            })
            runOnUiThread { refreshStatus() }
        }
    }

    // ------------------------------------------------------------------ Menu pages (GL thread)

    private fun closeMenu() {
        menu.hide()
        leaveCalibView()
    }

    /** GL thread: back from a calibration page to the plain video view. */
    private fun leaveCalibView() {
        renderer.mode = VrRenderer.Mode.VIDEO
        renderer.guide = false
        calib.aiming = false
    }

    // ---- Before start: put the glasses on, recenter, then start playback ----

    private val startPage: MenuPage by lazy {
        MenuPage(
            title = { videoTitle.ifBlank { getString(R.string.player_app_title) } },
            hint = { getString(R.string.player_start_hint) },
            rows = listOf(listOf(MenuItem.Button({ getString(R.string.player_start) }) { startPlayback() })),
            onBack = { runOnUiThread { finish() } },
            showStatus = true,
        )
    }

    /** GL thread. */
    private fun startPlayback() {
        if (started) return
        started = true
        tracker.recenter()
        // Failed before start (e.g. NAS unreachable): the start page has no Retry, so show the main menu with Retry instead of a black screen
        // (re-placed after the recenter, like the recenter key does)
        if (playerFailed) { menu.open(mainPage); replaceMenu = true } else closeMenu()
        runOnUiThread { player?.playWhenReady = true }
    }

    // ---- Main menu: like a normal player's bottom control bar, with only what is used every time you watch ----

    private fun hasNeighbor(d: Int) = playlistIndex >= 0 && (playlistIndex + d) in Playlist.items.indices

    private val mainPage: MenuPage by lazy {
        MenuPage(
            title = { videoTitle.ifBlank { getString(R.string.player_app_title) } },
            hint = { "" },
            rows = listOf(
                listOf(
                    MenuItem.Seek(
                        label = { fmtTime(posMs) + " / " + if (durMs > 0) fmtTime(durMs) else "--:--" },
                        fraction = { if (durMs > 0) posMs.toFloat() / durMs else -1f },
                        step = { d -> runOnUiThread { seekBy(d * 10_000L) } },
                        seekTo = { f ->
                            val dur = durMs
                            if (dur > 0) runOnUiThread { seekTo((f * dur).toLong()) }
                        },
                    ),
                ),
                listOf(
                    MenuItem.IconButton({ Icon.PREV }, { getString(R.string.player_prev_video) }, { hasNeighbor(-1) }) {
                        runOnUiThread { switchVideo(-1) }
                    },
                    MenuItem.IconButton({ Icon.REWIND }, { getString(R.string.player_seek_back_10s) }) {
                        runOnUiThread { seekBy(-10_000) }
                    },
                    MenuItem.IconButton(
                        icon = {
                            when {
                                playerFailed || playerEnded -> Icon.REPLAY
                                playing -> Icon.PAUSE
                                else -> Icon.PLAY
                            }
                        },
                        label = {
                            when {
                                playerFailed -> getString(R.string.player_retry)
                                playerEnded -> getString(R.string.player_replay)
                                playing -> getString(R.string.player_pause)
                                else -> getString(R.string.player_play)
                            }
                        },
                    ) { runOnUiThread { playButton() } },
                    MenuItem.IconButton({ Icon.FORWARD }, { getString(R.string.player_seek_fwd_10s) }) {
                        runOnUiThread { seekBy(10_000) }
                    },
                    MenuItem.IconButton({ Icon.NEXT }, { getString(R.string.player_next_video) }, { hasNeighbor(1) }) {
                        runOnUiThread { switchVideo(1) }
                    },
                    MenuItem.IconButton(
                        { Icon.ZOOM_OUT },
                        { getString(R.string.player_zoom_out, (renderer.videoZoom * 100).roundToInt()) },
                        { renderer.videoZoom > VrRenderer.VIDEO_ZOOM_MIN },
                    ) { renderer.adjustVideoZoom(-VrRenderer.VIDEO_ZOOM_STEP) },
                    MenuItem.IconButton(
                        { Icon.ZOOM_IN },
                        { getString(R.string.player_zoom_in, (renderer.videoZoom * 100).roundToInt()) },
                        { renderer.videoZoom < VrRenderer.VIDEO_ZOOM_MAX },
                    ) { renderer.adjustVideoZoom(VrRenderer.VIDEO_ZOOM_STEP) },
                    MenuItem.IconButton({ Icon.RECENTER }, { getString(R.string.player_recenter) }) {
                        tracker.recenter(); replaceMenu = true
                    },
                    MenuItem.IconButton({ Icon.SETTINGS }, { getString(R.string.player_settings) }) {
                        menu.open(settingsPage)
                    },
                    MenuItem.IconButton({ Icon.EXIT }, { getString(R.string.player_exit) }) {
                        runOnUiThread { finish() }
                    },
                ),
            ),
            onBack = { closeMenu() },
            showStatus = true,
            style = PageStyle.BAR,
            // The progress bar is cell 0 and the play button is the 3rd item in the icon row: pressing OK right after opening the menu still play/pauses
            initialFocus = 3,
        )
    }

    private val settingsPage: MenuPage by lazy {
        MenuPage(
            title = { getString(R.string.player_settings_title) },
            // Only the message, not the whole status line: the text area has five lines and the hint needs four
            hint = { listOf(message, getString(R.string.player_settings_hint)).filter { it.isNotBlank() }.joinToString("\n") },
            rows = listOf(
                listOf(MenuItem.Button({ getString(R.string.player_lens_calibration) }) { calib.openLens() }),
                listOf(MenuItem.Button({ getString(R.string.player_video_calibration) }) { calib.openScene() }),
                listOf(MenuItem.Button({
                    val l = renderer.scene.layout
                    if (l == VideoLayout.AUTO) getString(R.string.player_video_type_auto, layoutLabel(renderer.autoLayout))
                    else getString(R.string.player_video_type, layoutLabel(l))
                }) {
                    cycleLayout()
                }),
                listOf(MenuItem.Button({
                    getString(if (tracker.fullRecenter) R.string.player_recenter_full else R.string.player_recenter_horizontal)
                }) { toggleFullRecenter() }),
                listOf(MenuItem.Button({ getString(R.string.player_back) }) { menu.open(mainPage) }),
            ),
            onBack = { menu.open(mainPage) },
        )
    }

    private fun layoutLabel(l: VideoLayout): String = getString(l.labelRes)

    /** GL thread: cycle to the next video type and save it; the theater screen is reset to straight ahead (recenter). */
    private fun cycleLayout() = editScene {
        val s = renderer.scene.copy(layout = renderer.scene.layout.next())
        renderer.scene = s
        if (s.layout.effective(renderer.autoLayout).isTheater) tracker.recenter()
        replaceMenu = true
        saveScene(s)
    }

    /** GL thread: switch the recentering mode, remember it, and recenter immediately with the new mode. */
    private fun toggleFullRecenter() {
        val full = !tracker.fullRecenter
        tracker.fullRecenter = full
        tracker.recenter()
        replaceMenu = true
        io.execute { store.saveDevice(store.loadDevice().copy(fullRecenter = full)) }
    }

    private fun backToMain() {
        leaveCalibView()
        menu.open(mainPage)
        menu.placeInFront(lastHead)
    }

    // ------------------------------------------------------------------ Utilities

    /** Version label text: ORIGINAL_LABEL is an internal constant; on screen it is replaced with the "original" label in the current language. */
    private fun variantLabel(label: String) =
        if (label == ORIGINAL_LABEL) getString(R.string.player_variant_original) else label

    private fun systemPxPerMm(): Float {
        val dm = resources.displayMetrics
        return (dm.xdpi + dm.ydpi) / 2f / 25.4f
    }

    private fun goImmersive() {
        updateKeepScreenOn()
        WindowCompat.setDecorFitsSystemWindows(window, false)
        // Extend the picture into the notch/cutout area so the screen center equals the physical screen center
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }
}
