package com.example.vr180.vrui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import com.example.vr180.render.M3
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Menu item. Numeric values use a Stepper: the controller's left/right keys adjust, and gazing at − / + then pressing adjusts. */
sealed class MenuItem {
    /** selected marks the current choice in a row of options; it is separate from focus. */
    data class Button(
        val label: () -> String,
        val selected: () -> Boolean = { false },
        val action: () -> Unit,
    ) : MenuItem()

    data class Stepper(
        val label: String,
        val value: () -> String,
        val dec: () -> Unit,
        val inc: () -> Unit,
    ) : MenuItem()

    /**
     * Progress bar. The controller's left/right call step(±1); looking at a position on the bar and pressing confirm jumps there (seekTo receives 0..1).
     * fraction below 0 means the length is not yet known.
     */
    data class Seek(
        val label: () -> String,
        val fraction: () -> Float,
        val step: (dir: Int) -> Unit,
        val seekTo: (Float) -> Unit,
    ) : MenuItem()

    /** Icon button on the control bar; when focused its label is shown below the icon. When disabled it is drawn gray and does nothing when pressed. */
    data class IconButton(
        val icon: () -> Icon,
        val label: () -> String,
        val enabled: () -> Boolean = { true },
        val action: () -> Unit,
    ) : MenuItem()
}

/**
 * PANEL: the full text panel (settings, calibration).
 * BAR: a bottom control bar like a normal player; drawn only along the panel's lower edge, the rest is transparent so it does not block the video.
 */
enum class PageStyle { PANEL, BAR }

class MenuPage(
    /** Read on every redraw: after switching videos the main menu title must change too. */
    val title: () -> String,
    val hint: () -> String,
    val rows: List<List<MenuItem>>,
    val onBack: () -> Unit,
    val showStatus: Boolean = false,
    val style: PageStyle = PageStyle.PANEL,
    /** Focus when opening this page (cell index in reading order). */
    val initialFocus: Int = 0,
    /** Small text below the last row of a PANEL page (at most two lines). */
    val footer: () -> String = { "" },
)

enum class NavAction { UP, DOWN, LEFT, RIGHT, SELECT, BACK }

/**
 * World-fixed VR menu panel.
 * All methods must be called on the GL thread (driven by VrRenderer.frameHook and glView.queueEvent).
 * The panel is drawn on a Bitmap (Android Canvas, which can directly use CJK fonts) and handed to the shader as a texture.
 */
class VrMenu {
    private val bmpW = 1200
    private val bmpH = 1000
    val bitmap: Bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(bitmap)

    var visible = false
        private set
    var page: MenuPage? = null
        private set

    // Position of the panel in the world
    val f = floatArrayOf(0f, 0f, -1f)
    val r = floatArrayOf(1f, 0f, 0f)
    val u = floatArrayOf(0f, 1f, 0f)
    val half = floatArrayOf(tan(Math.toRadians(27.0)).toFloat(), 0f).also { it[1] = it[0] * 1000f / 1200f }

    private data class Cell(val item: MenuItem, val rect: RectF, val row: Int, val col: Int)
    private enum class Zone { NONE, DEC, INC }

    private var cells = listOf<Cell>()
    private var focus = 0
    private var gazeCell: Int? = null
    private var gazeZone = Zone.NONE
    private var gazeSeek = -1f          // gaze position on the progress bar, 0..1; -1 when not on the bar

    // Right after the panel is placed in front of the gaze, its center may land exactly on a cell (e.g. "Settings…" on the main menu).
    // Ignore that cell until the gaze moves to another cell; only then start taking focus, so pressing OK right after opening the menu still activates the originally focused item.
    private var gazeArmed = true
    private var gazeStart: Int? = null
    private var gazeStartSet = false
    private var dirty = true

    /** External text such as playback state; may be set from any thread. */
    @Volatile var status: String = ""

    fun show(p: MenuPage, head: FloatArray) {
        page = p
        layout()
        focus = p.initialFocus
        barReturn = p.initialFocus
        resetGaze()
        if (!visible) placeInFront(head)
        visible = true
        dirty = true
    }

    /** Change page but keep the panel position. */
    fun open(p: MenuPage) {
        page = p
        layout()
        focus = p.initialFocus
        barReturn = p.initialFocus
        resetGaze()
        dirty = true
    }

    // Gaze state indexes the old page's cells: if kept, the new page's cell at the same index would not take focus
    // until the gaze left and came back.
    private fun resetGaze() {
        gazeCell = null
        gazeZone = Zone.NONE
        gazeSeek = -1f
    }

    fun hide() {
        visible = false
        page = null
        dirty = true
    }

    /** Temporarily hide the panel, keeping the current page and focus (so the test pattern is visible during calibration). */
    fun conceal() {
        visible = false
        dirty = true
    }

    /** The panel hidden by conceal(). */
    val concealed get() = !visible && page != null

    /** Show the panel hidden by conceal() again, placing it in front of the gaze. */
    fun reveal(head: FloatArray, pitchDeg: Float?) {
        if (page == null) return
        placeInFront(head, pitchDeg)
        visible = true
        dirty = true
    }

    fun invalidate() { dirty = true }

    /**
     * Place the panel in front of the gaze. When pitchDeg is null, it follows the current gaze;
     * when an angle is given (e.g. -36°), it is placed slightly below horizontal forward so the center calibration pattern is not blocked.
     */
    fun placeInFront(head: FloatArray, pitchDeg: Float? = null) {
        gazeArmed = false
        gazeStartSet = false
        val fw = M3.apply(head, 0f, 0f, -1f)
        // Panel stays upright: the right direction is the vector in the horizontal plane
        var rx = -fw[2]; var rz = fw[0]
        val n = sqrt(rx * rx + rz * rz)
        if (n < 1e-3f) { rx = 1f; rz = 0f } else { rx /= n; rz /= n }
        val rr = floatArrayOf(rx, 0f, rz)
        val ff = if (pitchDeg == null) fw else {
            val p = Math.toRadians(pitchDeg.toDouble())
            val hx = rz; val hz = -rx            // horizontal forward = up × right
            floatArrayOf((hx * cos(p)).toFloat(), sin(p).toFloat(), (hz * cos(p)).toFloat())
        }
        System.arraycopy(normalize(ff), 0, f, 0, 3)
        System.arraycopy(rr, 0, r, 0, 3)
        System.arraycopy(normalize(cross(rr, f)), 0, u, 0, 3)
    }

    /** Called every frame: which item the gaze is on. Returns true if the panel needs to be re-uploaded. */
    fun onFrame(head: FloatArray): Boolean {
        if (visible) {
            val g = M3.apply(head, 0f, 0f, -1f)
            val df = dot(g, f)
            var hit: Int? = null
            var zone = Zone.NONE
            var seek = -1f
            if (df > 0.1f) {
                val px = dot(g, r) / df / half[0]
                val py = dot(g, u) / df / half[1]
                if (abs(px) <= 1f && abs(py) <= 1f) {
                    val bx = (px * 0.5f + 0.5f) * bmpW
                    val by = (0.5f - py * 0.5f) * bmpH
                    val idx = cells.indexOfFirst { it.rect.contains(bx, by) }
                    if (idx >= 0) {
                        hit = idx
                        val c = cells[idx]
                        if (c.item is MenuItem.Seek) {
                            // Quantize to 1/200 so small gaze movements do not redraw every frame
                            seek = (((bx - c.rect.left - seekInset) / (c.rect.width() - 2 * seekInset)).coerceIn(0f, 1f) * 200f).toInt() / 200f
                        }
                        if (c.item is MenuItem.Stepper) {
                            zone = when {
                                bx < c.rect.left + c.rect.width() * 0.22f -> Zone.DEC
                                bx > c.rect.right - c.rect.width() * 0.22f -> Zone.INC
                                else -> Zone.NONE
                            }
                        }
                    }
                }
            }
            if (!gazeArmed) {
                if (!gazeStartSet) { gazeStart = hit; gazeStartSet = true }
                if (hit != gazeStart) gazeArmed = true
                else { hit = null; zone = Zone.NONE; seek = -1f }
            }
            // Take focus only when the gaze moves onto "another" item, to avoid overriding the controller's selection
            if (hit != gazeCell) {
                gazeCell = hit
                if (hit != null) { focus = hit; rememberBarIcon() }
                dirty = true
            }
            if (zone != gazeZone) { gazeZone = zone; dirty = true }
            // Head jitter bounces at quantization boundaries: update only when the difference exceeds 1.5 cells, filtering out jitter-induced full redraws
            if ((seek < 0f) != (gazeSeek < 0f) || abs(seek - gazeSeek) >= 1.5f / 200f) {
                gazeSeek = seek; dirty = true
            }
        }
        // When the panel is hidden, do not draw or upload the texture (it is invalidated every second during playback); keep dirty set so it draws when next shown
        if (!dirty || !visible) return false
        draw()
        dirty = false
        return true
    }

    /** Controller (or Cardboard button) input. Returns whether it was handled. */
    fun handle(a: NavAction): Boolean {
        val p = page ?: return false
        if (!visible) return false
        if (cells.isEmpty()) return false
        val cur = cells[focus.coerceIn(cells.indices)]
        when (a) {
            // Up/down move to the previous/next cell in reading order: when a row has two value items (e.g. k1, k2),
            // left/right are already used to adjust values, so this is the only way to reach the right-hand cell
            NavAction.UP, NavAction.DOWN -> {
                focus = if (p.style == PageStyle.BAR) barVertical(cur, a == NavAction.UP)
                    else (focus + if (a == NavAction.UP) -1 else 1).coerceIn(cells.indices)
                gazeZone = Zone.NONE
            }
            NavAction.LEFT, NavAction.RIGHT -> {
                val item = cur.item
                if (item is MenuItem.Stepper) {
                    if (a == NavAction.LEFT) item.dec() else item.inc()
                } else if (item is MenuItem.Seek) {
                    item.step(if (a == NavAction.LEFT) -1 else 1)
                } else {
                    val next = cells.withIndex().filter { it.value.row == cur.row }
                        .firstOrNull { it.value.col == cur.col + if (a == NavAction.LEFT) -1 else 1 }
                    if (next != null) focus = next.index
                }
            }
            NavAction.SELECT -> when (val item = cur.item) {
                is MenuItem.Button -> item.action()
                is MenuItem.IconButton -> if (item.enabled()) item.action()
                // The gaze − / + zone only applies to the cell the gaze is on, so a gaze on A with focus on B does not adjust B
                is MenuItem.Stepper -> when (if (gazeCell == focus) gazeZone else Zone.NONE) {
                    Zone.DEC -> item.dec()
                    Zone.INC -> item.inc()
                    Zone.NONE -> {}
                }
                // Jump only when the gaze is on the progress bar; if focus is on the bar but the gaze is elsewhere, do nothing
                is MenuItem.Seek -> if (gazeCell == focus && gazeSeek >= 0f) item.seekTo(gazeSeek)
            }
            NavAction.BACK -> p.onBack()
        }
        rememberBarIcon()
        dirty = true
        return true
    }

    /** The last focused icon on the control bar (by controller or gaze); the play button when the page opens. */
    private var barReturn = -1

    private fun rememberBarIcon() {
        val c = cells.getOrNull(focus) ?: return
        if (page?.style == PageStyle.BAR && c.item is MenuItem.IconButton) barReturn = focus
    }

    /** Up/down on the control bar: moves between the progress bar and the icon row; returning to the icon row goes to the last focused icon. */
    private fun barVertical(cur: Cell, up: Boolean): Int {
        val target = cur.row + if (up) -1 else 1
        val row = cells.withIndex().filter { it.value.row == target }
        if (row.isEmpty()) return focus
        if (row.any { it.index == barReturn }) return barReturn
        return row.minBy { abs(it.value.rect.centerX() - cur.rect.centerX()) }.index
    }

    /** Whether the gaze is on an item (the Cardboard button uses this to choose between "select" and "close menu"). */
    fun isGazingAtItem() = visible && gazeCell != null

    /** Whether focus is on the progress bar (left/right is throttled while held). */
    fun focusedIsSeek(): Boolean =
        visible && cells.isNotEmpty() && cells[focus.coerceIn(cells.indices)].item is MenuItem.Seek

    /** Whether focus is on a value item (left/right accelerates only while held). */
    fun focusedIsStepper(): Boolean =
        visible && cells.isNotEmpty() && cells[focus.coerceIn(cells.indices)].item is MenuItem.Stepper

    // ---------------- Layout and drawing ----------------

    private val pad = 36f
    private val titleH = 84f
    private val hintH = 190f
    private val rowH = 82f
    private val gap = 10f
    private val footerGap = 20f
    private val seekInset = 24f   // progress bar inset on left and right; shared by gaze mapping and drawing

    // Control bar: a strip along the panel's lower edge. The panel center is the gaze direction at open; the control bar sits below it so the center of the video is not blocked
    private val barRect = RectF(40f, 573f, 1160f, 990f)
    private val barPad = 28f
    private val barSeekTop = barRect.top + 172f
    private val barSeekH = 70f
    private val barIconTop = barRect.top + 257f
    private val barIconH = 100f

    private fun layout() {
        val p = page ?: return
        if (p.style == PageStyle.BAR) { layoutBar(p); return }
        val list = ArrayList<Cell>()
        var y = pad + titleH + hintH
        p.rows.forEachIndexed { ri, row ->
            val w = (bmpW - 2 * pad - gap * (row.size - 1)) / row.size
            row.forEachIndexed { ci, item ->
                val x = pad + ci * (w + gap)
                list += Cell(item, RectF(x, y, x + w, y + rowH - gap), ri, ci)
            }
            y += rowH
        }
        cells = list
    }

    /** The control bar has two rows: the first is the progress bar, the second is icons. */
    private fun layoutBar(p: MenuPage) {
        val list = ArrayList<Cell>()
        val left = barRect.left + barPad
        val inner = barRect.width() - 2 * barPad
        p.rows.forEachIndexed { ri, row ->
            val top = if (ri == 0) barSeekTop else barIconTop
            val h = if (ri == 0) barSeekH else barIconH
            val w = (inner - gap * (row.size - 1)) / row.size
            row.forEachIndexed { ci, item ->
                val x = left + ci * (w + gap)
                list += Cell(item, RectF(x, top, x + w, top + h), ri, ci)
            }
        }
        cells = list
    }

    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(235, 22, 24, 30) }
    private val cellBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(255, 48, 52, 62) }
    private val focusBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(255, 40, 98, 180) }
    private val selectedBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(255, 32, 104, 84) }
    // The focus fill alone is only about 2:1 against the other cells; the outline makes it clear through the lens
    private val focusLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 5f
    }
    private val zoneBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(255, 230, 160, 40) }
    private val trackBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(255, 90, 95, 108) }
    private val trackFg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val seekTextPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 30f; textAlign = Paint.Align.CENTER
    }
    private val zoneHintBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(90, 230, 160, 40) }
    private val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 52f; typeface = Typeface.DEFAULT_BOLD
    }
    private val hintPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(200, 205, 215); textSize = 30f
    }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 38f; textAlign = Paint.Align.CENTER
    }
    private val barTitlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 34f; typeface = Typeface.DEFAULT_BOLD
    }
    private val barStatusPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(200, 205, 215); textSize = 32f
    }
    private val barLabelPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 32f; textAlign = Paint.Align.CENTER
    }
    private val iconPainter = IconPainter()
    private val iconOn = Color.WHITE
    private val iconOff = Color.rgb(100, 104, 115)

    private fun draw() {
        canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        val p = page ?: return
        if (p.style == PageStyle.BAR) { drawBar(p); return }
        // The background ends below the last row, so short pages cover less of the video
        val footer = p.footer().takeIf { it.isNotBlank() }?.let { textBlock(it, hintPaint, bmpW - 2 * pad, 2) }
        val rowsBottom = cells.lastOrNull()?.rect?.bottom ?: (pad + titleH + hintH)
        val bottom = rowsBottom + pad + (footer?.let { it.height + footerGap } ?: 0f)
        canvas.drawRoundRect(RectF(0f, 0f, bmpW.toFloat(), bottom.coerceAtMost(bmpH.toFloat())), 36f, 36f, bg)
        val title = TextUtils.ellipsize(p.title(), titlePaint, bmpW - 2 * pad, TextUtils.TruncateAt.END).toString()
        canvas.drawText(title, pad, pad + 52f, titlePaint)

        // Status (including error messages) goes before the description: when over 5 lines, the description is cut off, not the error message
        val hint = listOf(if (p.showStatus) status else "", p.hint())
            .filter { it.isNotBlank() }.joinToString("\n")
        drawBlock(textBlock(hint, hintPaint, bmpW - 2 * pad, 5), pad, pad + titleH)
        footer?.let { drawBlock(it, pad, rowsBottom + footerGap) }

        cells.forEachIndexed { i, c ->
            val focused = i == focus
            val selected = (c.item as? MenuItem.Button)?.selected?.invoke() == true
            canvas.drawRoundRect(c.rect, 18f, 18f, if (selected) selectedBg else if (focused) focusBg else cellBg)
            val baseline = c.rect.centerY() + 13f
            when (val item = c.item) {
                is MenuItem.Button ->
                    canvas.drawText(item.label(), c.rect.centerX(), baseline, textPaint)
                is MenuItem.Stepper -> {
                    val zw = c.rect.width() * 0.22f
                    val left = RectF(c.rect.left, c.rect.top, c.rect.left + zw, c.rect.bottom)
                    val right = RectF(c.rect.right - zw, c.rect.top, c.rect.right, c.rect.bottom)
                    if (focused && gazeCell == i) {
                        // Keys do nothing when the gaze is centered: faintly mark both sides to hint at looking at − or + to adjust
                        canvas.drawRoundRect(left, 18f, 18f, if (gazeZone == Zone.DEC) zoneBg else zoneHintBg)
                        canvas.drawRoundRect(right, 18f, 18f, if (gazeZone == Zone.INC) zoneBg else zoneHintBg)
                    }
                    canvas.drawText("−", left.centerX(), baseline, textPaint)
                    canvas.drawText("+", right.centerX(), baseline, textPaint)
                    canvas.drawText("${item.label}  ${item.value()}", c.rect.centerX(), baseline, textPaint)
                }
                is MenuItem.Seek -> drawSeek(item, c.rect, i)
                is MenuItem.IconButton -> drawIconCell(item, c.rect)
            }
            if (focused) drawFocusLine(c.rect)
        }
    }

    private fun textBlock(text: String, paint: TextPaint, width: Float, maxLines: Int): StaticLayout =
        StaticLayout.Builder.obtain(text, 0, text.length, paint, width.toInt())
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).setMaxLines(maxLines)
            .setEllipsize(TextUtils.TruncateAt.END).build()

    private fun drawBlock(block: StaticLayout, x: Float, y: Float) {
        canvas.save()
        canvas.translate(x, y)
        block.draw(canvas)
        canvas.restore()
    }

    /** Drawn inside the cell, so it does not touch the neighbors. */
    private fun drawFocusLine(rect: RectF) {
        val inset = focusLine.strokeWidth / 2f
        canvas.drawRoundRect(rect.left + inset, rect.top + inset, rect.right - inset, rect.bottom - inset, 16f, 16f, focusLine)
    }

    private fun drawSeek(item: MenuItem.Seek, rect: RectF, i: Int) {
        canvas.drawText(item.label(), rect.centerX(), rect.top + 34f, seekTextPaint)
        val bar = RectF(rect.left + seekInset, rect.bottom - 22f, rect.right - seekInset, rect.bottom - 12f)
        canvas.drawRoundRect(bar, 5f, 5f, trackBg)
        val frac = item.fraction()
        if (frac >= 0f) {
            val done = RectF(bar.left, bar.top, bar.left + bar.width() * frac.coerceIn(0f, 1f), bar.bottom)
            canvas.drawRoundRect(done, 5f, 5f, trackFg)
        }
        if (gazeCell == i && gazeSeek >= 0f) {
            val x = bar.left + bar.width() * gazeSeek
            canvas.drawRect(x - 3f, rect.top + 6f, x + 3f, rect.bottom - 6f, zoneBg)
        }
    }

    private fun drawBar(p: MenuPage) {
        canvas.drawRoundRect(barRect, 28f, 28f, bg)
        val textW = barRect.width() - 2 * barPad
        val title = TextUtils.ellipsize(p.title(), barTitlePaint, textW, TextUtils.TruncateAt.END).toString()
        canvas.drawText(title, barRect.left + barPad, barRect.top + barPad + 34f, barTitlePaint)

        // Status (error message first): at most two lines, the rest is cut off
        val st = if (p.showStatus) status else ""
        if (st.isNotBlank()) {
            drawBlock(textBlock(st, barStatusPaint, textW, 2), barRect.left + barPad, barRect.top + barPad + 52f)
        }

        cells.forEachIndexed { i, c ->
            val focused = i == focus
            when (val item = c.item) {
                is MenuItem.Seek -> {
                    canvas.drawRoundRect(c.rect, 18f, 18f, if (focused) focusBg else cellBg)
                    drawSeek(item, c.rect, i)
                }
                is MenuItem.IconButton -> {
                    if (focused) canvas.drawRoundRect(c.rect, 18f, 18f, focusBg)
                    drawIconCell(item, c.rect)
                }
                is MenuItem.Button -> {
                    canvas.drawRoundRect(c.rect, 18f, 18f, if (focused) focusBg else cellBg)
                    canvas.drawText(item.label(), c.rect.centerX(), c.rect.centerY() + 13f, textPaint)
                }
                is MenuItem.Stepper -> {}
            }
            if (focused) drawFocusLine(c.rect)
        }

        // Name of the focused icon: icons under the lens are blurry, so text avoids mis-presses
        val fc = cells.getOrNull(focus)
        val fi = fc?.item
        if (fc != null && fi is MenuItem.IconButton) {
            val label = fi.label()
            val half = barLabelPaint.measureText(label) / 2f
            val x = fc.rect.centerX().coerceIn(barRect.left + barPad + half, barRect.right - barPad - half)
            canvas.drawText(label, x, barIconTop + barIconH + 40f, barLabelPaint)
        }
    }

    private fun drawIconCell(item: MenuItem.IconButton, rect: RectF) {
        iconPainter.draw(canvas, item.icon(), rect.centerX(), rect.centerY(), 28f, if (item.enabled()) iconOn else iconOff)
    }

    private fun dot(a: FloatArray, b: FloatArray) = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
    private fun cross(a: FloatArray, b: FloatArray) = floatArrayOf(
        a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])
    private fun normalize(a: FloatArray): FloatArray {
        val n = sqrt(dot(a, a)).coerceAtLeast(1e-6f)
        return floatArrayOf(a[0] / n, a[1] / n, a[2] / n)
    }
}
