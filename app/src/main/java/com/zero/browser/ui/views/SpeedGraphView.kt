package com.zero.browser.ui.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.zero.browser.R

class SpeedGraphView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var samples: List<Long> = emptyList()

    private val lineColor = ContextCompat.getColor(context, R.color.graph_line)
    private val fillColor = ContextCompat.getColor(context, R.color.graph_fill)
    private val gridColor = ContextCompat.getColor(context, R.color.divider)

    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = lineColor
        strokeWidth = resources.displayMetrics.density * 2.2f
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val baseLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = gridColor
        strokeWidth = resources.displayMetrics.density * 0.8f
        style = Paint.Style.STROKE
    }

    private val linePath = Path()
    private val fillPath = Path()

    fun setSamples(newSamples: List<Long>) {
        samples = newSamples
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fillPaint.shader = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            fillColor, 0x00000000,
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val padTop = h * 0.14f
        val padBottom = h * 0.12f
        val drawH = (h - padTop - padBottom).coerceAtLeast(1f)

        canvas.drawLine(0f, h - padBottom, w, h - padBottom, baseLinePaint)

        val data = if (samples.size >= 2) samples else listOf(0L, 0L)
        val maxVal = (data.maxOrNull() ?: 1L).coerceAtLeast(1024L)
        val stepX = w / (data.size - 1).coerceAtLeast(1)

        linePath.reset()
        fillPath.reset()

        var prevX = 0f
        var prevY = (h - padBottom) - ((data[0].toFloat() / maxVal.toFloat()) * drawH)
        linePath.moveTo(prevX, prevY)
        fillPath.moveTo(0f, h - padBottom)
        fillPath.lineTo(prevX, prevY)

        for (i in 1 until data.size) {
            val x = i * stepX
            val y = (h - padBottom) - ((data[i].toFloat() / maxVal.toFloat()) * drawH)
            val midX = (prevX + x) * 0.5f
            linePath.cubicTo(midX, prevY, midX, y, x, y)
            fillPath.cubicTo(midX, prevY, midX, y, x, y)
            prevX = x
            prevY = y
        }

        fillPath.lineTo(w, h - padBottom)
        fillPath.close()

        canvas.drawPath(fillPath, fillPaint)
        canvas.drawPath(linePath, linePaint)
    }
}
