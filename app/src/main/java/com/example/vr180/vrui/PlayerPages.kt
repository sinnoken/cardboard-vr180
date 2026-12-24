package com.example.vr180.vrui

import android.content.Context
import com.example.vr180.R
import com.example.vr180.model.VideoLayout
import com.example.vr180.model.labelRes
import com.example.vr180.player.fmtTime
import com.example.vr180.render.VrRenderer
import kotlin.math.roundToInt

/** What the player's own pages show and do. All calls are on the GL thread; the host moves work to other threads itself. */
internal interface PlayerPagesHost {
    val renderer: VrRenderer
    val menu: VrMenu
    val calib: CalibrationPages
    val videoTitle: String
    /** Last message (errors, save results); empty when there is none. */
    val message: String
    /** Decoder and controller, for troubleshooting. */
    val deviceInfo: String
    val posMs: Long
    /** 0 when not known yet. */
    val durMs: Long
    val playing: Boolean
    val playerFailed: Boolean
    val playerEnded: Boolean
    val fullRecenter: Boolean
    /** Whether the playlist has a previous (-1) or next (+1) video. */
    fun hasNeighbor(d: Int): Boolean
    fun startPlayback()
    fun playButton()
    fun seekBy(ms: Long)
    fun seekTo(ms: Long)
    fun switchVideo(d: Int)
    fun recenter()
    fun toggleFullRecenter()
    fun cycleLayout()
    fun closeMenu()
    fun finish()
}

/** The start page, the control bar and the VR settings page. The calibration pages are in [CalibrationPages]. */
internal class PlayerPages(private val context: Context, private val host: PlayerPagesHost) {

    private val renderer get() = host.renderer
    private val menu get() = host.menu

    private fun title() = host.videoTitle.ifBlank { context.getString(R.string.player_app_title) }

    // ---- Before start: put the glasses on, recenter, then start playback ----

    val startPage: MenuPage by lazy {
        MenuPage(
            title = ::title,
            hint = { context.getString(R.string.player_start_hint) },
            rows = listOf(listOf(MenuItem.Button({ context.getString(R.string.player_start) }) { host.startPlayback() })),
            onBack = { host.finish() },
            showStatus = true,
        )
    }

    // ---- Main menu: like a normal player's bottom control bar, with only what is used every time you watch ----

    val mainPage: MenuPage by lazy {
        MenuPage(
            title = ::title,
            hint = { "" },
            rows = listOf(
                listOf(
                    MenuItem.Seek(
                        label = { fmtTime(host.posMs) + " / " + if (host.durMs > 0) fmtTime(host.durMs) else "--:--" },
                        fraction = { if (host.durMs > 0) host.posMs.toFloat() / host.durMs else -1f },
                        step = { d -> host.seekBy(d * 10_000L) },
                        seekTo = { f ->
                            val dur = host.durMs
                            if (dur > 0) host.seekTo((f * dur).toLong())
                        },
                    ),
                ),
                listOf(
                    MenuItem.IconButton({ Icon.PREV }, { context.getString(R.string.player_prev_video) }, { host.hasNeighbor(-1) }) {
                        host.switchVideo(-1)
                    },
                    MenuItem.IconButton({ Icon.REWIND }, { context.getString(R.string.player_seek_back_10s) }) {
                        host.seekBy(-10_000)
                    },
                    MenuItem.IconButton(
                        icon = {
                            when {
                                host.playerFailed || host.playerEnded -> Icon.REPLAY
                                host.playing -> Icon.PAUSE
                                else -> Icon.PLAY
                            }
                        },
                        label = {
                            context.getString(
                                when {
                                    host.playerFailed -> R.string.player_retry
                                    host.playerEnded -> R.string.player_replay
                                    host.playing -> R.string.player_pause
                                    else -> R.string.player_play
                                }
                            )
                        },
                    ) { host.playButton() },
                    MenuItem.IconButton({ Icon.FORWARD }, { context.getString(R.string.player_seek_fwd_10s) }) {
                        host.seekBy(10_000)
                    },
                    MenuItem.IconButton({ Icon.NEXT }, { context.getString(R.string.player_next_video) }, { host.hasNeighbor(1) }) {
                        host.switchVideo(1)
                    },
                    MenuItem.IconButton(
                        { Icon.ZOOM_OUT },
                        { context.getString(R.string.player_zoom_out, (renderer.videoZoom * 100).roundToInt()) },
                        { renderer.videoZoom > VrRenderer.VIDEO_ZOOM_MIN },
                    ) { renderer.adjustVideoZoom(-VrRenderer.VIDEO_ZOOM_STEP) },
                    MenuItem.IconButton(
                        { Icon.ZOOM_IN },
                        { context.getString(R.string.player_zoom_in, (renderer.videoZoom * 100).roundToInt()) },
                        { renderer.videoZoom < VrRenderer.VIDEO_ZOOM_MAX },
                    ) { renderer.adjustVideoZoom(VrRenderer.VIDEO_ZOOM_STEP) },
                    MenuItem.IconButton({ Icon.RECENTER }, { context.getString(R.string.player_recenter) }) { host.recenter() },
                    MenuItem.IconButton({ Icon.SETTINGS }, { context.getString(R.string.player_settings) }) { menu.open(settingsPage) },
                    MenuItem.IconButton({ Icon.EXIT }, { context.getString(R.string.player_exit) }) { host.finish() },
                ),
            ),
            onBack = { host.closeMenu() },
            showStatus = true,
            style = PageStyle.BAR,
            // The progress bar is cell 0 and the play button is the 3rd item in the icon row: pressing OK right after opening the menu still play/pauses
            initialFocus = 3,
        )
    }

    val settingsPage: MenuPage by lazy {
        MenuPage(
            title = { context.getString(R.string.player_settings_title) },
            // Only the message, not the whole status line: the text area has five lines, the longest message takes two and the hint three
            hint = { listOf(host.message, context.getString(R.string.player_settings_hint)).filter { it.isNotBlank() }.joinToString("\n") },
            rows = listOf(
                listOf(MenuItem.Button({ context.getString(R.string.player_lens_calibration) }) { host.calib.openLens() }),
                listOf(MenuItem.Button({ context.getString(R.string.player_video_calibration) }) { host.calib.openScene() }),
                listOf(MenuItem.Button({
                    val l = renderer.scene.layout
                    if (l == VideoLayout.AUTO) context.getString(R.string.player_video_type_auto, context.getString(renderer.autoLayout.labelRes))
                    else context.getString(R.string.player_video_type, context.getString(l.labelRes))
                }) { host.cycleLayout() }),
                listOf(MenuItem.Button({
                    context.getString(if (host.fullRecenter) R.string.player_recenter_full else R.string.player_recenter_horizontal)
                }) { host.toggleFullRecenter() }),
                listOf(MenuItem.Button({ context.getString(R.string.player_back) }) { menu.open(mainPage) }),
            ),
            onBack = { menu.open(mainPage) },
            footer = { host.deviceInfo },
        )
    }
}
