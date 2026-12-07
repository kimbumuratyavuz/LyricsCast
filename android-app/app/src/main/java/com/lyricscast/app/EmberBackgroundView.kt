package com.lyricscast.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.max

/**
 * Draws the warm dark crimson-ember radial gradient safely on all Android versions
 * including Android 4.4 KitKat (API 19), avoiding XML radial percentage radius bugs.
 */
class EmberBackgroundView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val paint = Paint(Paint.DITHER_FLAG)
    private var shaderBuiltForW = -1
    private var shaderBuiltForH = -1

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildShader(w, h)
    }

    private fun rebuildShader(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        if (w == shaderBuiltForW && h == shaderBuiltForH) return
        shaderBuiltForW = w
        shaderBuiltForH = h

        val cx = w * 0.5f
        val cy = h * 0.46f
        val radius = max(w, h) * 0.72f

        paint.shader = RadialGradient(
            cx,
            cy,
            radius,
            intArrayOf(
                0xFF4A1A0D.toInt(),
                0xFF341108.toInt(),
                0xFF1D0904.toInt(),
                0xFF0E0403.toInt()
            ),
            floatArrayOf(0.0f, 0.36f, 0.72f, 1.0f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        if (shaderBuiltForW != width || shaderBuiltForH != height) {
            rebuildShader(width, height)
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
    }
}
