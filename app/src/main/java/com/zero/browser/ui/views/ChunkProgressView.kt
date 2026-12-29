package com.zero.browser.ui.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.zero.browser.R

class ChunkProgressView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var fractions: List<Float> = listOf(0f)

    private val emptyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.chunk_empty)
        style = Paint.Style.FILL
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.accent_blue)
        style = Paint.Style.FILL
    }

    private val rect = RectF()

    fun setChunkFractions(list: List<Float>) {
        fractions = if (list.isEmpty()) listOf(0f) else list
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val count = fractions.size.coerceAtLeast(1)
        val gap = resources.displayMetrics.density * 3f
        val radius = height * 0.35f
        val totalGap = gap * (count - 1)
        val segWidth = ((width - totalGap) / count.toFloat()).coerceAtLeast(2f)

        for (i in 0 until count) {
            val left = i * (segWidth + gap)
            val right = left + segWidth
            rect.set(left, 0f, right, height.toFloat())
            canvas.drawRoundRect(rect, radius, radius, emptyPaint)

            val f = fractions[i].coerceIn(0f, 1f)
            if (f > 0f) {
                val filledRight = left + (segWidth * f)
                rect.set(left, 0f, filledRight, height.toFloat())
                canvas.drawRoundRect(rect, radius, radius, fillPaint)
            }
        }
    }
}
