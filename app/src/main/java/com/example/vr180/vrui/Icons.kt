package com.example.vr180.vrui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.cos
import kotlin.math.sin

/** Control bar icons, drawn with simple geometry, so no icon font or image files are needed. */
enum class Icon { PLAY, PAUSE, REPLAY, REWIND, FORWARD, PREV, NEXT, ZOOM_OUT, ZOOM_IN, RECENTER, SETTINGS, EXIT }

/** Draws control bar icons; keeps its own Paint and Path, so they are reused rather than allocated each time. */
internal class IconPainter {
    private val iconFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val iconStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND
    }
    private val path = Path()

    /** s: icon radius (pixels). */
    fun draw(canvas: Canvas, icon: Icon, cx: Float, cy: Float, s: Float, color: Int) {
        iconFill.color = color
        iconStroke.color = color
        iconStroke.strokeWidth = s * 0.22f
        iconStroke.strokeCap = Paint.Cap.ROUND
        fun tri(tipX: Float, baseX: Float, h: Float = s * 0.8f) {
            path.reset()
            path.moveTo(baseX, cy - h); path.lineTo(baseX, cy + h); path.lineTo(tipX, cy); path.close()
            canvas.drawPath(path, iconFill)
        }
        when (icon) {
            Icon.PLAY -> tri(cx + s * 0.9f, cx - s * 0.6f, s)
            Icon.PAUSE -> {
                canvas.drawRect(cx - s * 0.75f, cy - s * 0.85f, cx - s * 0.2f, cy + s * 0.85f, iconFill)
                canvas.drawRect(cx + s * 0.2f, cy - s * 0.85f, cx + s * 0.75f, cy + s * 0.85f, iconFill)
            }
            Icon.REWIND -> { tri(cx - s, cx); tri(cx, cx + s) }
            Icon.FORWARD -> { tri(cx + s, cx); tri(cx, cx - s) }
            Icon.PREV -> {
                canvas.drawRect(cx - s * 0.9f, cy - s * 0.8f, cx - s * 0.62f, cy + s * 0.8f, iconFill)
                tri(cx - s * 0.62f, cx + s * 0.8f)
            }
            Icon.NEXT -> {
                canvas.drawRect(cx + s * 0.62f, cy - s * 0.8f, cx + s * 0.9f, cy + s * 0.8f, iconFill)
                tri(cx + s * 0.62f, cx - s * 0.8f)
            }
            Icon.ZOOM_OUT, Icon.ZOOM_IN -> {
                canvas.drawCircle(cx - s * 0.18f, cy - s * 0.18f, s * 0.48f, iconStroke)
                canvas.drawLine(cx + s * 0.2f, cy + s * 0.2f, cx + s * 0.82f, cy + s * 0.82f, iconStroke)
                canvas.drawLine(cx - s * 0.45f, cy - s * 0.18f, cx + s * 0.09f, cy - s * 0.18f, iconStroke)
                if (icon == Icon.ZOOM_IN) {
                    canvas.drawLine(cx - s * 0.18f, cy - s * 0.45f, cx - s * 0.18f, cy + s * 0.09f, iconStroke)
                }
            }
            Icon.REPLAY -> {
                val r = s * 0.7f
                canvas.drawArc(RectF(cx - r, cy - r, cx + r, cy + r), -60f, 300f, false, iconStroke)
                // The arrow is at the arc's start point (upper right)
                val a = Math.toRadians(-60.0)
                val ax = cx + r * cos(a).toFloat()
                val ay = cy + r * sin(a).toFloat()
                path.reset()
                path.moveTo(ax - s * 0.45f, ay - s * 0.2f); path.lineTo(ax + s * 0.2f, ay - s * 0.45f)
                path.lineTo(ax + s * 0.1f, ay + s * 0.3f); path.close()
                canvas.drawPath(path, iconFill)
            }
            Icon.RECENTER -> {
                canvas.drawCircle(cx, cy, s * 0.6f, iconStroke)
                canvas.drawCircle(cx, cy, s * 0.16f, iconFill)
                for ((dx, dy) in listOf(1f to 0f, -1f to 0f, 0f to 1f, 0f to -1f)) {
                    canvas.drawLine(cx + dx * s * 0.6f, cy + dy * s * 0.6f, cx + dx * s, cy + dy * s, iconStroke)
                }
            }
            Icon.SETTINGS -> {
                canvas.drawCircle(cx, cy, s * 0.5f, iconStroke)
                iconStroke.strokeWidth = s * 0.28f
                iconStroke.strokeCap = Paint.Cap.BUTT
                for (k in 0 until 8) {
                    val a = Math.toRadians(k * 45.0)
                    val dx = cos(a).toFloat()
                    val dy = sin(a).toFloat()
                    canvas.drawLine(cx + dx * s * 0.6f, cy + dy * s * 0.6f, cx + dx * s * 0.95f, cy + dy * s * 0.95f, iconStroke)
                }
            }
            Icon.EXIT -> {
                val d = s * 0.7f
                canvas.drawLine(cx - d, cy - d, cx + d, cy + d, iconStroke)
                canvas.drawLine(cx - d, cy + d, cx + d, cy - d, iconStroke)
            }
        }
    }
}
